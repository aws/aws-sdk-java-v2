/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 * You may not use this file except in compliance with the License.
 * A copy of the License is located at
 *
 *  http://aws.amazon.com/apache2.0
 *
 * or in the "license" file accompanying this file. This file is distributed
 * on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

package software.amazon.awssdk.s3.mockserver.testarchive.functional.uploadStreams;


import static org.assertj.core.api.Assertions.assertThat;

import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import software.amazon.awssdk.checksums.internal.Crc32Checksum;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.async.AsyncRequestBodySplitConfiguration;
import software.amazon.awssdk.core.async.CloseableAsyncRequestBody;
import software.amazon.awssdk.core.async.SdkPublisher;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.ExchangeState;
import software.amazon.awssdk.s3.mockserver.server.MockResponder;
import software.amazon.awssdk.s3.mockserver.server.Request;
import software.amazon.awssdk.s3.mockserver.server.RequestMatchers;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

public class MpuRetryBodyReplayTest extends S3TestBase {

    private static final long SIZE = 10L * 1024 * 1024;

    private static final long PART = 8L * 1024 * 1024;
    private static final long RESUB_SIZE = 2 * PART;

    private static final long SHORT_DECLARED = 5 * PART;
    private static final long SHORT_MISSING = 256 * 1024;

    private static AsyncRequestBody constantBody(long size) {
        Payload.filled((byte) 'A', Math.toIntExact(size));
        return filledBody(size, size);
    }

    private static AsyncRequestBody shortBody() {
        return filledBody(SHORT_DECLARED, SHORT_DECLARED - SHORT_MISSING);
    }

    private static AsyncRequestBody filledBody(long declared, long emitted) {
        return new AsyncRequestBody() {
            @Override
            public Optional<Long> contentLength() {
                return Optional.of(declared);
            }

            @Override
            public void subscribe(Subscriber<? super ByteBuffer> subscriber) {
                subscriber.onSubscribe(new FilledSubscription(subscriber, emitted, (byte) 'A'));
            }
        };
    }


    private static final Pattern PART_NUMBER = Pattern.compile("[?&]partNumber=(\\d+)");

    private void registerMpuWithOnePartFailing(boolean rejectRetry) {
        AtomicReference<String> failedPart = new AtomicReference<>();
        mockServer().enqueueResponder(new MockResponder() {
            @Override
            public boolean matches(Request request) {
                String part = partNumber(request);
                return part != null && failedPart.compareAndSet(null, part);
            }

            @Override
            public Response respond(Request request, byte[] body) {
                return PutMpuMockResponders.internalError();
            }
        });
        if (rejectRetry) {
            AtomicBoolean rejected = new AtomicBoolean(false);
            mockServer().enqueueResponder(new MockResponder() {
                @Override
                public boolean matches(Request request) {
                    String part = partNumber(request);
                    return part != null && part.equals(failedPart.get()) && rejected.compareAndSet(false, true);
                }

                @Override
                public Response respond(Request request, byte[] body) {
                    return PutMpuMockResponders.badDigest(request);
                }
            });
        }
        PutMpuMockResponders.registerMultipartUpload(mockServer());
    }

    private static String partNumber(Request request) {
        if (!RequestMatchers.method("PUT").test(request) || request.path() == null) {
            return null;
        }
        Matcher m = PART_NUMBER.matcher(request.path());
        return m.find() ? m.group(1) : null;
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#nettyNioAndAwsCrtAsyncWithMultipartOn")
    void putObject_standardBodyPartRetryOnManagedMpu_failsAndAbortsOnce(ClientConfig config) {
        S3AsyncClient s3 = asyncClient(config);
        registerMpuWithOnePartFailing(false);

        Throwable thrown = expectThrows(ExecutionException.class,
                () -> FutureWait.await(s3.putObject(putRequest(), constantBody(SIZE)))).getCause();
        assertThat(thrown).as(() -> "expected an SdkClientException, got " + (thrown == null ? "null" : thrown.getClass()))
                .isInstanceOf(SdkClientException.class);

        awaitWireQuiescence();

        assertThat(mockServer().exchangesMatching(S3RequestFilters.completeMultipartUpload()))
                .as("a part that could not be retried must not complete the upload").isEmpty();
        assertThat(mockServer().exchangesMatching(S3RequestFilters.abortMultipartUpload()).size())
                .as("a failed managed MPU should abort exactly once").isEqualTo(1);
        assertThat(mockServer().exchanges().stream()
                        .filter(e -> S3RequestFilters.uploadPart().test(e.request()))
                        .anyMatch(e -> e.state() == ExchangeState.REQUEST_ABORTED
                                || e.state() == ExchangeState.FAILED))
                                        .as(() -> "expected an abandoned part upload, saw " + mockServer().exchanges().stream()
                        .map(e -> e.request().method() + " " + e.state()).collect(Collectors.toList())).isTrue();
        mockServer().clearExchanges();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#nettyNioAndAwsCrtAsyncWithMultipartOn")
    void putObject_resubscribablePartMutatedOnRetry_resendsPinnedChecksum(ClientConfig config) {
        S3AsyncClient s3 = asyncClient(config);
        registerMpuWithOnePartFailing(true);

        expectS3Error("BadDigest", () -> FutureWait.await(s3.putObject(putRequest(), resubscribableMutatingBody())));
        awaitWireQuiescence();

        List<CapturedRequest> retriedPart = mockServer().exchangesMatching(S3RequestFilters.uploadPart())
                .stream().map(e -> e.request())
                .collect(java.util.stream.Collectors.groupingBy(r -> r.queryParameter("partNumber")))
                .values().stream()
                .filter(attempts -> attempts.size() > 1)
                .reduce((a, b) -> {
                    throw new AssertionError("expected exactly one part to be attempted twice; parts seen: "
                            + mockServer().exchangesMatching(S3RequestFilters.uploadPart()).stream()
                                    .map(e -> e.request().queryParameter("partNumber")).collect(Collectors.toList()));
                })
                .orElseThrow(() -> new AssertionError("expected exactly one part to be attempted twice; parts seen: "
                        + mockServer().exchangesMatching(S3RequestFilters.uploadPart()).stream()
                                .map(e -> e.request().queryParameter("partNumber")).collect(Collectors.toList())));
        assertThat(retriedPart).as("the retried part is attempted exactly twice").hasSize(2);
        byte[] body0 = bodyOf(retriedPart.get(0));
        byte[] body1 = bodyOf(retriedPart.get(1));
        assertThat((char) body0[0]).as("first attempt of the retried part should be 'A'").isEqualTo('A');
        assertThat((char) body1[0]).as("the retry of that part should diverge to 'B'").isEqualTo('B');
        String crc0 = crc32Trailer(retriedPart.get(0));
        String crc1 = crc32Trailer(retriedPart.get(1));
        Payload first = Payload.filled((byte) 'A', Math.toIntExact(PART));
        Payload retry = Payload.filled((byte) 'B', Math.toIntExact(PART));
        assertThat(retriedPart.get(0).fullBodyDigest()).as("the first attempt sends the whole 'A' part")
                .isEqualTo(first.sha256());
        assertThat(retriedPart.get(1).fullBodyDigest()).as("the retry sends the whole 'B' part")
                .isEqualTo(retry.sha256());
        assertThat(crc0).as("the first attempt carries the CRC32 of the 'A' part").isEqualTo(crc32(first.toByteArray()));
        assertThat(crc1).as("the part CRC32 trailer must be pinned across attempts").isEqualTo(crc0);
        assertThat(crc1).as("the 'B' retry's trailer must NOT match its own body — the BadDigest condition")
                .isNotEqualTo(crc32(retry.toByteArray()));
        CapturedRequest create = mockServer().exchangeMatching(S3RequestFilters.createMultipartUpload()).request();
        assertThat(create.header("x-amz-checksum-algorithm")).isEqualTo("CRC32");
        assertThat(create.headers()).as(() -> "create: " + create.headers()).doesNotContainKey("x-amz-checksum-type");
        assertThat(retriedPart.get(1).header("x-amz-sdk-checksum-algorithm")).isEqualTo("CRC32");
        mockServer().clearExchanges();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#nettyNioAndAwsCrtAsyncWithMultipartOn")
    void putObject_shortBodyOnManagedMpu_isRejected(ClientConfig config) {
        S3AsyncClient s3 = asyncClient(config);
        runShortBody(s3);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#crtCreate")
    void putObject_shortBodyOnCrtMpu_isRejected(ClientConfig config) {
        S3AsyncClient s3 = asyncClient(config);
        runShortBody(s3);
    }

    private void runShortBody(S3AsyncClient s3) {
        PutMpuMockResponders.registerMultipartUpload(mockServer());
        Throwable thrown = expectThrows(ExecutionException.class,
                () -> FutureWait.await(s3.putObject(putRequest(), shortBody()))).getCause();
        assertThat(thrown).as(() -> "expected an SdkClientException, got " + (thrown == null ? "null" : thrown.getClass()))
                .isInstanceOf(SdkClientException.class);
        awaitWireQuiescence();

        assertThat(mockServer().exchangesMatching(S3RequestFilters.completeMultipartUpload()))
                .as("a short body must not be completed as an object").isEmpty();
        mockServer().clearExchanges();
    }

    private PutObjectRequest putRequest() {
        return PutObjectRequest.builder().bucket(bucket()).key("mpu-retry-body-replay").build();
    }

    private static byte[] bodyOf(CapturedRequest req) {
        return req.decodedBody() != null ? req.decodedBody() : req.rawBody();
    }

    private static String crc32Trailer(CapturedRequest req) {
        List<String> v = req.trailingHeaders().get("x-amz-checksum-crc32");
        return v == null || v.isEmpty() ? null : v.get(0);
    }

    private static String crc32(byte[] data) {
        Crc32Checksum checksum = new Crc32Checksum();
        checksum.update(data, 0, data.length);
        return Base64.getEncoder().encodeToString(checksum.getChecksumBytes());
    }

    private static AsyncRequestBody resubscribableMutatingBody() {
        return resubscribableBody(true);
    }

    private static AsyncRequestBody resubscribableBody(boolean mutateOnResubscribe) {
        int parts = (int) (RESUB_SIZE / PART);
        Payload.filled((byte) 'A', Math.toIntExact(RESUB_SIZE));
        Payload.filled((byte) 'A', Math.toIntExact(PART));
        if (mutateOnResubscribe) {
            Payload.filled((byte) 'B', Math.toIntExact(PART));
        }
        return new AsyncRequestBody() {
            @Override
            public Optional<Long> contentLength() {
                return Optional.of(RESUB_SIZE);
            }

            @Override
            public void subscribe(Subscriber<? super ByteBuffer> s) {
                s.onSubscribe(new Subscription() {
                    @Override
                    public void request(long n) {
                        s.onError(new IllegalStateException("expected splitCloseable, not direct subscribe"));
                    }
                    @Override
                    public void cancel() {
                    }
                });
            }

            @Override
            public SdkPublisher<CloseableAsyncRequestBody> splitCloseable(AsyncRequestBodySplitConfiguration config) {
                return subscriber -> subscriber.onSubscribe(new Subscription() {
                    private int emitted;
                    @Override
                    public void request(long n) {
                        while (n-- > 0 && emitted < parts) {
                            emitted++;
                            subscriber.onNext(new ResubscribablePart(PART, mutateOnResubscribe));
                        }
                        if (emitted >= parts) {
                            subscriber.onComplete();
                        }
                    }
                    @Override
                    public void cancel() {
                    }
                });
            }
        };
    }

    private static final class ResubscribablePart implements CloseableAsyncRequestBody {
        private final long length;
        private final boolean mutateOnResubscribe;
        private final AtomicInteger subscriptions = new AtomicInteger();

        ResubscribablePart(long length, boolean mutateOnResubscribe) {
            this.length = length;
            this.mutateOnResubscribe = mutateOnResubscribe;
        }

        @Override
        public Optional<Long> contentLength() {
            return Optional.of(length);
        }

        @Override
        public void close() {
        }

        @Override
        public void subscribe(Subscriber<? super ByteBuffer> subscriber) {
            boolean resubscribe = subscriptions.getAndIncrement() > 0;
            byte fill = (byte) (mutateOnResubscribe && resubscribe ? 'B' : 'A');
            subscriber.onSubscribe(new FilledSubscription(subscriber, length, fill));
        }
    }
}
