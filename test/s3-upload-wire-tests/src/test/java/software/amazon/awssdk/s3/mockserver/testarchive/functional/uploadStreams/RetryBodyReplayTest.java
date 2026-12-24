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

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.checksums.internal.Crc32Checksum;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.HttpClient;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.invariants.SingleReaderInputStream;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.ExchangeState;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.services.s3.S3Client;

public class RetryBodyReplayTest extends S3TestBase {

    private static final String KEY = "mockserver-test-key";
    private static final byte[] PAYLOAD = "hello from mockserver put-body".getBytes(StandardCharsets.UTF_8);

    @BeforeEach
    void declareSources() {
        Payload.declare(PAYLOAD);
    }

    static Stream<Arguments> allSyncCalls() {
        return Sweep.clients()
                .group(HttpClientFeature.class, HttpClientFeature.AllSync.class)
                .with(UploadCall.both())
                .arguments();
    }

    static Stream<Arguments> allSyncButAwsCrtCalls() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.Apache.class, HttpClientFeature.Apache5.class,
                        HttpClientFeature.UrlConnection.class)
                .with(UploadCall.both())
                .arguments();
    }

    private static InputStream nonResettable(byte[] bytes) {
        return new FilterInputStream(SingleReaderInputStream.wrap(new ByteArrayInputStream(bytes), "test body")) {
            @Override
            public boolean markSupported() {
                return false;
            }
            @Override
            public synchronized void mark(int readLimit) {
            }
            @Override
            public synchronized void reset() throws IOException {
                throw new IOException("mark/reset not supported");
            }
        };
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("allSyncCalls")
    void putObjectOrUploadPart_nonResettableStreamRetry_failsWithOneAttempt(ClientConfig config, UploadCall call) {
        S3Client s3 = syncClient(config);
        CannedResponses.inOrder(mockServer(), Response.builder().statusCode(500).build(), okResponse());

        IllegalStateException thrown = expectThrows(IllegalStateException.class,
                () -> call.send(s3, bucket(), KEY,
                        RequestBody.fromInputStream(nonResettable(PAYLOAD), PAYLOAD.length)));
        assertThat(thrown.getMessage()).as(() -> "unexpected rejection: " + thrown)
                .contains("does not support mark/reset, and was already read once");

        List<CapturedRequest> attempts = mockServer().takeRequests();
        assertThat(attempts.size()).as(() -> "expected a single attempt, saw:\n" + render(attempts)).isEqualTo(1);
        assertBody(attempts.get(0), PAYLOAD.length, PAYLOAD);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("allSyncButAwsCrtCalls")
    void putObjectOrUploadPart_providerReyieldsConsumedStream_rejectsShortRetry(ClientConfig config, UploadCall call) {
        ConfiguredClient c = client(config);
        reyieldConsumedStreamOnRetry(c, call, RetryBodyReplayTest::assertShortBodyRejected);
    }

    private void reyieldConsumedStreamOnRetry(ConfiguredClient c, UploadCall call, Consumer<RuntimeException> rejection) {
        InputStream consumedOnRetry = SingleReaderInputStream.wrap(new ByteArrayInputStream(PAYLOAD), "test body");
        ContentStreamProvider faulty = () -> consumedOnRetry;

        CannedResponses.inOrder(mockServer(), Response.builder().statusCode(500).build(), okResponse());

        RuntimeException thrown = expectThrows(RuntimeException.class,
                () -> call.send(c.client(), bucket(), KEY,
                        RequestBody.fromContentProvider(faulty, PAYLOAD.length, "application/octet-stream")));
        rejection.accept(thrown);

        awaitAttemptsAtRest(2, 2);
        if (c.value(HttpClientFeature.class) == HttpClient.Type.APACHE5) {
            assertApache5RetryAttempts(c);
            return;
        }
        List<CapturedRequest> attempts = mockServer().requests();
        assertThat(attempts.size()).as(() -> "expected two attempts, saw:\n" + render(attempts)).isEqualTo(2);
        assertBody(attempts.get(0), PAYLOAD.length, PAYLOAD);
        assertUploadStartedButNotDelivered(c, 2, 0);
    }

    private void assertApache5RetryAttempts(ConfiguredClient c) {
        awaitAttemptsAtRest(1, 2);
        List<CapturedRequest> attempts = mockServer().requests();
        assertThat(attempts.size() == 1 || attempts.size() == 2)
                .as(() -> "expected one or two attempts, saw:\n" + render(attempts)).isTrue();
        assertBody(attempts.get(0), PAYLOAD.length, PAYLOAD);
        if (attempts.size() == 1) {
            assertTotalRequests(1);
            return;
        }
        assertUploadStartedButNotDelivered(c, 2, 0);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("allSyncCalls")
    void putObjectOrUploadPart_mutatingProviderOnRetry_resendsPinnedChecksum(ClientConfig config, UploadCall call) {
        S3Client s3 = syncClient(config);
        byte[] first = repeat('A', 24);
        byte[] second = repeat('B', 24);
        int[] invocation = {0};
        ContentStreamProvider mutating =
                () -> SingleReaderInputStream.wrap(
                        new ByteArrayInputStream(invocation[0]++ == 0 ? first : second), "test body");

        CannedResponses.inOrder(mockServer(), Response.builder().statusCode(500).build(), okResponse());
        call.send(s3, bucket(), KEY,
                RequestBody.fromContentProvider(mutating, first.length, "application/octet-stream"));

        List<CapturedRequest> attempts = mockServer().takeRequests();
        assertThat(attempts.size()).as(() -> "expected two attempts, saw:\n" + render(attempts)).isEqualTo(2);
        assertBody(attempts.get(0), first.length, first);
        assertBody(attempts.get(1), second.length, second);
        assertThat(java.util.Arrays.equals(bodyOf(attempts.get(0)), bodyOf(attempts.get(1))))
                .as("the two attempts should have carried different bytes").isFalse();

        String crc0 = crc32Trailer(attempts.get(0));
        String crc1 = crc32Trailer(attempts.get(1));
        assertThat(crc0).as(() -> "attempt 0 should carry an x-amz-checksum-crc32 trailer").isNotNull();
        assertThat(crc1).as("the CRC32 trailer must be pinned (identical) across attempts").isEqualTo(crc0);

        assertThat(crc0).as("attempt 0's trailer should be CRC32 of its own body").isEqualTo(crc32(first));
        assertThat(crc1).as("the retry re-sends the pinned CRC32 of the FIRST body").isEqualTo(crc32(first));
        assertThat(crc1).as("the retry's trailer must NOT match its own body — this is the BadDigest condition")
                .isNotEqualTo(crc32(bodyOf(attempts.get(1))));
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("allSyncButAwsCrtCalls")
    void putObjectOrUploadPart_providerShorterThanDeclaredLength_isRejected(ClientConfig config, UploadCall call) {
        ConfiguredClient c = client(config);
        sendShorterThanDeclaredLength(c, call, RetryBodyReplayTest::assertShortBodyRejected);
    }

    private void sendShorterThanDeclaredLength(ConfiguredClient c, UploadCall call, Consumer<RuntimeException> rejection) {
        byte[] shorter = "short".getBytes(StandardCharsets.UTF_8);
        ContentStreamProvider provider = () -> SingleReaderInputStream.wrap(new ByteArrayInputStream(shorter), "test body");

        RuntimeException thrown = expectThrows(RuntimeException.class,
                () -> call.send(c.client(), bucket(), KEY,
                        RequestBody.fromContentProvider(provider, shorter.length + 1, "application/octet-stream")));
        rejection.accept(thrown);

        assertUploadStartedButNotDelivered(c, 0, 1, 0);
    }

    private static final long ABORT_SETTLE_MILLIS = 5_000;

    private static final long AT_REST_MILLIS = 1_000;

    private void awaitAttemptsAtRest(int min, int max) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ABORT_SETTLE_MILLIS);
        if (min > 0) {
            mockServer().awaitExchangeCount(min, S3Server.Inclusion.REGISTERED, ABORT_SETTLE_MILLIS);
        }
        String last = wireSignature();
        long unchangedSince = System.nanoTime();
        while (System.nanoTime() < deadline) {
            List<CapturedExchange> exchanges = mockServer().exchanges();
            if (exchanges.size() >= max && exchanges.stream().allMatch(CapturedExchange::settled)) {
                return;
            }
            String now = wireSignature();
            if (!now.equals(last)) {
                last = now;
                unchangedSince = System.nanoTime();
            } else if (System.nanoTime() - unchangedSince >= TimeUnit.MILLISECONDS.toNanos(AT_REST_MILLIS)) {
                return;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private String wireSignature() {
        return mockServer().exchanges().stream()
                .map(e -> e.state() + ":" + e.request().fullBodyLength())
                .collect(Collectors.joining(","));
    }

    private void assertUploadStartedButNotDelivered(ConfiguredClient c, int expectedAttempts,
                                                    long deliveredOnLast) {
        assertUploadStartedButNotDelivered(c, expectedAttempts, expectedAttempts, deliveredOnLast);
    }

    private void assertUploadStartedButNotDelivered(ConfiguredClient c, int minAttempts,
                                                    int maxAttempts, long deliveredOnLast) {
        awaitAttemptsAtRest(minAttempts, maxAttempts);
        List<CapturedExchange> exchanges = mockServer().exchanges();
        assertThat(exchanges.size() >= minAttempts && exchanges.size() <= maxAttempts)
                .as(() -> "expected " + (minAttempts == maxAttempts ? String.valueOf(minAttempts)
                        : minAttempts + "-" + maxAttempts) + " attempt(s) on the wire, saw "
                        + exchanges.size() + ":\n"
                        + render(exchanges.stream().map(CapturedExchange::request).collect(Collectors.toList()))).isTrue();
        if (exchanges.isEmpty()) {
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
        assertTotalRequests(exchanges.size());
    }

    private static java.util.Set<ExchangeState> acceptableAbortStates(ConfiguredClient c) {
        return c.value(HttpClientFeature.class) == HttpClient.Type.URL_CONNECTION
                ? Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(ExchangeState.REQUEST_ABORTED, ExchangeState.REQUEST_STREAMING)))
                : Collections.singleton(ExchangeState.REQUEST_ABORTED);
    }

    private static void assertShortBodyRejected(RuntimeException thrown) {
        assertThat(thrown).as(() -> "expected the SDK's IllegalStateException, but got: " + thrown)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fewer bytes than the specified content-length");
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
}
