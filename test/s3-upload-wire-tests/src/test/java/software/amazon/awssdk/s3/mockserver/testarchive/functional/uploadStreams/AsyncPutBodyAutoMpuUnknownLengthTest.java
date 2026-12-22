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
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.async.AsyncRequestBodySplitConfiguration;
import software.amazon.awssdk.core.async.CloseableAsyncRequestBody;
import software.amazon.awssdk.core.async.SdkPublisher;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.RequestMatchers;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

public class AsyncPutBodyAutoMpuUnknownLengthTest extends S3TestBase {

    private static final long PART = 8L * 1024 * 1024;

    private static final long TOTAL = 3 * PART;

    private static final long QUIESCENCE_IDLE_MILLIS = 500;
    private static final long QUIESCENCE_TIMEOUT_MILLIS = 15_000;

    private static AsyncRequestBody unknownLengthBody(long size) {
        Payload.filled((byte) 'A', Math.toIntExact(size));
        return new AsyncRequestBody() {
            @Override
            public Optional<Long> contentLength() {
                return Optional.empty();
            }

            @Override
            public void subscribe(Subscriber<? super ByteBuffer> subscriber) {
                subscriber.onSubscribe(new FilledSubscription(subscriber, size, (byte) 'A'));
            }
        };
    }

    private void registerMpuWithOnePartFailing() {
        AtomicBoolean failed = new AtomicBoolean(false);
        mockServer().enqueueResponder(
                RequestMatchers.method("PUT").and(RequestMatchers.pathContains("partNumber")),
                (req, body) -> failed.compareAndSet(false, true)
                        ? Response.builder().status(500).build()
                        : Response.builder().header("ETag", "\"etag-part\"").build());
        PutMpuMockResponders.registerMultipartUpload(mockServer());
    }

    private void drainLateTrafficAndClear() {
        mockServer().awaitQuiescence(QUIESCENCE_IDLE_MILLIS, QUIESCENCE_TIMEOUT_MILLIS);
        mockServer().clearExchanges();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#nettyNioAndAwsCrtAsyncWithMultipartOn")
    void putObject_unknownLengthStandardBodyOnManagedMpu_cannotRetryPart(ClientConfig config) {
        S3AsyncClient s3 = asyncClient(config);
        registerMpuWithOnePartFailing();

        Throwable thrown = expectThrows(ExecutionException.class,
                () -> FutureWait.await(s3.putObject(putRequest(), unknownLengthBody(TOTAL)))).getCause();
        assertThat(thrown).as(() -> "expected an SdkClientException, got " + (thrown == null ? "null" : thrown.getClass()))
                .isInstanceOf(SdkClientException.class);

        assertThat(mockServer().exchangesMatching(S3RequestFilters.completeMultipartUpload()))
                .as("a part that could not be retried must not complete the upload").isEmpty();
        drainLateTrafficAndClear();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#crtCreate")
    void putObject_unknownLengthBodyOnCrtMpu_replaysCachedPart(ClientConfig config) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        registerMpuWithOnePartFailing();

        FutureWait.await(s3.putObject(putRequest(), unknownLengthBody(TOTAL)));

        assertThat(mockServer().exchangesMatching(S3RequestFilters.completeMultipartUpload()))
                .as("CRT should replay the cached part and complete the upload").isNotEmpty();
        for (CapturedRequest part : mockServer().exchangesMatching(S3RequestFilters.uploadPart())
                .stream().map(e -> e.request()).collect(Collectors.toList())) {
            byte[] body = bodyOf(part);
            assertThat(body.length > 0 && body[0] != 'A').as("every part attempt should carry the cached 'A' bytes").isFalse();
        }
        drainLateTrafficAndClear();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#nettyNioWithMultipartOn")
    void putObject_resubscribablePartShorterOnRetry_isRejected(ClientConfig config) {
        S3AsyncClient s3 = asyncClient(config);
        registerMpuWithOnePartFailing();

        Throwable thrown = expectThrows(ExecutionException.class,
                () -> FutureWait.await(s3.putObject(putRequest(), resubscribableShrinkingBody()))).getCause();
        assertThat(thrown).as(() -> "expected an SdkClientException, got " + (thrown == null ? "null" : thrown.getClass()))
                .isInstanceOf(SdkClientException.class);

        assertThat(mockServer().exchangesMatching(S3RequestFilters.completeMultipartUpload()))
                .as("a short part retry must not complete the upload").isEmpty();
        drainLateTrafficAndClear();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#nettyNioWithMultipartOn")
    void putObject_synchronousSplitPublisherNoRetry_uploadsEveryPart(ClientConfig config) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        PutMpuMockResponders.registerMultipartUpload(mockServer());

        FutureWait.await(s3.putObject(putRequest(), resubscribableShrinkingBody()));

        assertThat(mockServer().exchangesMatching(S3RequestFilters.uploadPart()).stream()
                .map(e -> e.request().queryParameters().get("partNumber").get(0) + ":" + declaredLength(e.request()))
                .sorted().collect(Collectors.toList()))
                .as("every part of the body is uploaded, declaring its full length")
                .containsExactly("1:" + PART, "2:" + PART, "3:" + PART);
        assertThat(mockServer().exchangesMatching(S3RequestFilters.completeMultipartUpload()))
                .as("one CompleteMultipartUpload")
                .hasSize(1)
                .allSatisfy(e -> assertThat(new String(bodyOf(e.request()), StandardCharsets.UTF_8))
                        .as("CompleteMultipartUpload lists all three parts")
                        .contains("<PartNumber>1</PartNumber>", "<PartNumber>2</PartNumber>",
                                "<PartNumber>3</PartNumber>"));
        drainLateTrafficAndClear();
    }

    private PutObjectRequest putRequest() {
        return PutObjectRequest.builder().bucket(bucket()).key("async-put-body-unknown-length").build();
    }

    private static String declaredLength(CapturedRequest req) {
        java.util.List<String> decoded = req.headers().get("x-amz-decoded-content-length");
        java.util.List<String> plain = req.headers().get("content-length");
        return decoded != null && !decoded.isEmpty() ? decoded.get(0) : plain == null || plain.isEmpty() ? "none" : plain.get(0);
    }

    private static byte[] bodyOf(CapturedRequest req) {
        return req.decodedBody() != null ? req.decodedBody() : req.rawBody();
    }

    private static AsyncRequestBody resubscribableShrinkingBody() {
        int parts = 3;
        Payload.filled((byte) 'A', Math.toIntExact(parts * PART));
        Payload.filled((byte) 'A', Math.toIntExact(PART));
        Payload.filled((byte) 'A', Math.toIntExact(PART / 2));
        return new AsyncRequestBody() {
            @Override
            public Optional<Long> contentLength() {
                return Optional.empty();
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
                            subscriber.onNext(new ShrinkingPart());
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

    private static final class ShrinkingPart implements CloseableAsyncRequestBody {
        private final AtomicInteger subscriptions = new AtomicInteger();

        @Override
        public Optional<Long> contentLength() {
            return Optional.of(PART);
        }

        @Override
        public void close() {
        }

        @Override
        public void subscribe(Subscriber<? super ByteBuffer> subscriber) {
            long total = subscriptions.getAndIncrement() == 0 ? PART : PART / 2;
            subscriber.onSubscribe(new FilledSubscription(subscriber, total, (byte) 'A'));
        }
    }
}
