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
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import software.amazon.awssdk.checksums.internal.Crc32Checksum;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.HttpClient;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.ExchangeState;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;

public class AsyncPublisherUploadPartRetryBodyReplayTest extends S3TestBase {

    private static final String KEY = "mockserver-test-key";
    private static final String UPLOAD_ID = "mockserver-fake-upload-id";

    private static AsyncRequestBody emittingPublisher(long declaredLength, byte[]... emissions) {
        AtomicInteger subscription = new AtomicInteger();
        return new AsyncRequestBody() {
            @Override
            public Optional<Long> contentLength() {
                return Optional.of(declaredLength);
            }

            @Override
            public void subscribe(Subscriber<? super ByteBuffer> subscriber) {
                int i = Math.min(subscription.getAndIncrement(), emissions.length - 1);
                byte[] data = emissions[i];
                subscriber.onSubscribe(new Subscription() {
                    private boolean delivered;
                    @Override
                    public void request(long n) {
                        if (!delivered) {
                            delivered = true;
                            subscriber.onNext(ByteBuffer.wrap(data));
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

    private static AsyncRequestBody oneShotPublisher(byte[] body) {
        AtomicInteger subscription = new AtomicInteger();
        return new AsyncRequestBody() {
            @Override
            public Optional<Long> contentLength() {
                return Optional.of((long) body.length);
            }

            @Override
            public void subscribe(Subscriber<? super ByteBuffer> subscriber) {
                if (subscription.getAndIncrement() == 0) {
                    subscriber.onSubscribe(new Subscription() {
                        private boolean delivered;
                        @Override
                        public void request(long n) {
                            if (!delivered) {
                                delivered = true;
                                subscriber.onNext(ByteBuffer.wrap(body));
                                subscriber.onComplete();
                            }
                        }
                        @Override
                        public void cancel() {
                        }
                    });
                } else {
                    subscriber.onSubscribe(new Subscription() {
                        @Override
                        public void request(long n) {
                            subscriber.onError(new IllegalStateException(
                                    "publisher is one-shot, cannot re-subscribe for a retry"));
                        }
                        @Override
                        public void cancel() {
                        }
                    });
                }
            }
        };
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#allAsync")
    void uploadPart_mutatingPublisherOnRetry_resendsPinnedChecksum(ClientConfig config) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        byte[] first = repeat('A', 24);
        byte[] second = repeat('B', 24);

        CannedResponses.inOrder(mockServer(), Response.builder().statusCode(500).build(), okResponse());
        FutureWait.await(s3.uploadPart(uploadPartRequest(), emittingPublisher(first.length, first, second)));

        List<CapturedRequest> attempts = mockServer().takeRequests();
        assertThat(attempts.size()).as(() -> "expected two attempts, saw:\n" + render(attempts)).isEqualTo(2);

        String crc0 = crc32Trailer(attempts.get(0));
        String crc1 = crc32Trailer(attempts.get(1));
        assertThat(crc0).as(() -> "attempt 0 should carry an x-amz-checksum-crc32 trailer").isNotNull();
        assertThat(crc1).as("the CRC32 trailer must be pinned (identical) across attempts").isEqualTo(crc0);

        if (isManagedCrt(s3)) {
            assertBody(attempts.get(0), first.length, first);
            assertBody(attempts.get(1), first.length, first);
            assertThat(crc1).as("managed CRT replays the first body, so its trailer matches").isEqualTo(crc32(first));
        } else {
            assertBody(attempts.get(0), first.length, first);
            assertBody(attempts.get(1), second.length, second);
            assertThat(java.util.Arrays.equals(bodyOf(attempts.get(0)), bodyOf(attempts.get(1))))
                    .as("the two attempts should have carried different bytes").isFalse();
            assertThat(crc1).as("the retry re-sends the pinned CRC32 of the FIRST body").isEqualTo(crc32(first));
            assertThat(crc1).as("the retry's trailer must NOT match its own body — this is the BadDigest condition")
                    .isNotEqualTo(crc32(bodyOf(attempts.get(1))));
        }
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#allAsync")
    void uploadPart_nonReplayablePublisherRetry_failsOrReplaysOnManagedCrt(ClientConfig config) throws Exception {
        ConfiguredClient c = client(config);
        S3AsyncClient s3 = c.asyncClient();
        byte[] payload = repeat('A', 24);

        CannedResponses.inOrder(mockServer(), Response.builder().statusCode(500).build(), okResponse());
        AsyncRequestBody body = oneShotPublisher(payload);

        if (isManagedCrt(s3)) {
            FutureWait.await(s3.uploadPart(uploadPartRequest(), body));
            List<CapturedRequest> attempts = mockServer().takeRequests();
            assertThat(attempts.size()).as(() -> "expected two attempts, saw:\n" + render(attempts)).isEqualTo(2);
            for (CapturedRequest req : attempts) {
                assertBody(req, payload.length, payload);
            }
        } else {
            expectThrows(ExecutionException.class, () -> FutureWait.await(s3.uploadPart(uploadPartRequest(), body)));
            int expected = isCrtHttp(c) ? CRT_PUBLISHER_ATTEMPTS : 1;
            mockServer().awaitExchangeCount(expected, S3Server.Inclusion.SETTLED, ABORT_SETTLE_MILLIS);
            List<CapturedRequest> attempts = mockServer().requests();
            assertThat(attempts.size()).as(() -> "expected " + expected + " attempt(s), saw:\n" + render(attempts))
                    .isEqualTo(expected);
            assertBody(attempts.get(0), payload.length, payload);
            if (expected > 1) {
                assertUploadStartedButNotDelivered(c, expected, 0);
            } else {
                assertTotalRequests(1);
            }
        }
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#allAsync")
    void uploadPart_publisherShorterThanDeclaredLength_isRejected(ClientConfig config) {
        ConfiguredClient c = client(config);
        S3AsyncClient s3 = c.asyncClient();
        byte[] shorter = "short".getBytes(StandardCharsets.UTF_8);
        ShortBodyPublisher body = ShortBodyPublisher.forClient(c, mockServer(), shorter, HEAD_WAIT_MILLIS);

        expectThrows(ExecutionException.class, () -> FutureWait.await(s3.uploadPart(uploadPartRequest(), body)));
        if (body.waitsForHead()) {
            assertThat(body.emissionsWithoutHead()).as("the server registered the request head before the body emitted its bytes")
                    .isEqualTo(0);
        }

        assertUploadStartedButNotDelivered(c, shortBodyAttempts(c), shorter.length);
    }

    private static byte[] repeat(char c, int count) {
        byte[] b = new byte[count];
        java.util.Arrays.fill(b, (byte) c);
        return Payload.declare(b);
    }

    private static Response okResponse() {
        return Response.builder()
                .addHeader("ETag", "\"d41d8cd98f00b204e9800998ecf8427e\"")
                .build();
    }

    private UploadPartRequest uploadPartRequest() {
        return UploadPartRequest.builder().bucket(bucket()).key(KEY).uploadId(UPLOAD_ID).partNumber(1).build();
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

    private static void assertBody(CapturedRequest req, long expectedLength, byte[] expectedBytes) {
        String length = req.headers().containsKey("x-amz-decoded-content-length")
                ? req.header("x-amz-decoded-content-length")
                : req.header("content-length");
        assertThat(Long.parseLong(length)).as("content length on the wire").isEqualTo(expectedLength);
        assertThat(bodyOf(req)).as("request body on the wire").isEqualTo(expectedBytes);
    }

    private static String render(List<CapturedRequest> requests) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < requests.size(); i++) {
            sb.append("--- request ").append(i).append(" ---\n").append(requests.get(i)).append('\n');
        }
        return sb.toString();
    }

    private static final int CRT_PUBLISHER_ATTEMPTS = 2;

    private static final long ABORT_SETTLE_MILLIS = 5_000;

    private static final long HEAD_WAIT_MILLIS = 5_000;

    private void assertUploadStartedButNotDelivered(ConfiguredClient c, int expectedAttempts,
                                                    long deliveredOnLast) {
        mockServer().awaitExchangeCount(expectedAttempts, S3Server.Inclusion.SETTLED,
                ABORT_SETTLE_MILLIS);
        List<CapturedExchange> exchanges = mockServer().exchanges();
        assertThat(exchanges.size()).as(() -> "expected " + expectedAttempts + " attempt(s) on the wire, saw:\n"
                        + render(exchanges.stream().map(CapturedExchange::request).collect(Collectors.toList())))
                                .isEqualTo(expectedAttempts);
        if (expectedAttempts == 0) {
            assertTotalRequests(0);
            return;
        }
        CapturedExchange last = exchanges.get(exchanges.size() - 1);
        long declared = Long.parseLong(last.request().header("x-amz-decoded-content-length"));
        assertThat(last.request().fullBodyLength())
                .as(() -> "the final attempt declared " + declared + " byte(s); the wire should carry"
                        + " exactly " + deliveredOnLast + " of them").isEqualTo(deliveredOnLast);
        assertThat(acceptableAbortStates(c))
                .as(() -> "unexpected state for an abandoned upload on " + c.value(HttpClientFeature.class)
                        + ": " + last.state() + ", expected one of " + acceptableAbortStates(c)).contains(last.state());
        assertTotalRequests(expectedAttempts);
    }

    private static java.util.Set<ExchangeState> acceptableAbortStates(ConfiguredClient c) {
        return c.value(HttpClientFeature.class) == HttpClient.Type.URL_CONNECTION
                ? Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(ExchangeState.REQUEST_ABORTED, ExchangeState.REQUEST_STREAMING)))
                : Collections.singleton(ExchangeState.REQUEST_ABORTED);
    }

    private static boolean isCrtHttp(ConfiguredClient c) {
        return c.value(HttpClientFeature.class) == HttpClient.Type.AWS_CRT_ASYNC;
    }

    private static int shortBodyAttempts(ConfiguredClient c) {
        return c.value(HttpClientFeature.class) == HttpClient.Type.CRT_CREATE ? 0 : 1;
    }

}
