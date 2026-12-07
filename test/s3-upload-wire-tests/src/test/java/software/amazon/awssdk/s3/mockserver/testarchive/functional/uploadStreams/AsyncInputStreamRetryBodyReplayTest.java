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
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.async.AsyncRequestBody;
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
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

public class AsyncInputStreamRetryBodyReplayTest extends S3TestBase {

    private static final String KEY = "mockserver-test-key";
    private static final byte[] PAYLOAD = "hello from mockserver async-put-body".getBytes(StandardCharsets.UTF_8);

    @BeforeEach
    void declareSources() {
        Payload.declare(PAYLOAD);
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
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#crtCreate")
    void putObject_nonResettableInputStreamRetryOnManagedCrt_replaysTheBody(ClientConfig config) throws Exception {
        ConfiguredClient c = client(config);
        S3AsyncClient s3 = c.asyncClient();
        CannedResponses.inOrder(mockServer(), Response.builder().statusCode(500).build(), okResponse());

        ExecutorService reader = Executors.newSingleThreadExecutor();
        try {
            AsyncRequestBody body = AsyncRequestBody.fromInputStream(
                    nonResettable(PAYLOAD), (long) PAYLOAD.length, reader);

            FutureWait.await(s3.putObject(putRequest(), body));
            List<CapturedRequest> attempts = mockServer().takeRequests();
            assertThat(attempts.size()).as(() -> "expected two attempts, saw:\n" + render(attempts)).isEqualTo(2);
            for (CapturedRequest req : attempts) {
                assertBody(req, PAYLOAD.length, PAYLOAD);
            }
        } finally {
            reader.shutdownNow();
        }
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#allAsync")
    void putObject_inputStreamShorterThanDeclaredLength_isRejected(ClientConfig config) {
        ConfiguredClient c = client(config);
        S3AsyncClient s3 = c.asyncClient();
        byte[] shorter = "short".getBytes(StandardCharsets.UTF_8);
        ExecutorService reader = Executors.newSingleThreadExecutor();
        try {
            AsyncRequestBody body = AsyncRequestBody.fromInputStream(
                    SingleReaderInputStream.wrap(new ByteArrayInputStream(shorter), "test body"),
                    (long) (shorter.length + 1), reader);

            expectThrows(ExecutionException.class, () -> FutureWait.await(s3.putObject(putRequest(), body)));
        } finally {
            reader.shutdownNow();
        }

        assertUploadStartedButNotDelivered(c, shortBodyAttempts(c), 0);
    }

    private static Response okResponse() {
        return Response.builder()
                .addHeader("ETag", "\"d41d8cd98f00b204e9800998ecf8427e\"")
                .build();
    }

    private PutObjectRequest putRequest() {
        return PutObjectRequest.builder().bucket(bucket()).key(KEY).build();
    }

    private static void assertBody(CapturedRequest req, long expectedLength, byte[] expectedBytes) {
        String length = req.headers().containsKey("x-amz-decoded-content-length")
                ? req.header("x-amz-decoded-content-length")
                : req.header("content-length");
        assertThat(Long.parseLong(length)).as("content length on the wire").isEqualTo(expectedLength);
        byte[] body = req.decodedBody() != null ? req.decodedBody() : req.rawBody();
        assertThat(body).as("request body on the wire").isEqualTo(expectedBytes);
    }

    private static String render(List<CapturedRequest> requests) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < requests.size(); i++) {
            sb.append("--- request ").append(i).append(" ---\n").append(requests.get(i)).append('\n');
        }
        return sb.toString();
    }

    private static final long ABORT_SETTLE_MILLIS = 5_000;

    private void assertUploadStartedButNotDelivered(ConfiguredClient c, int expectedAttempts,
                                                    long deliveredOnLast) {
        assertUploadStartedButNotDelivered(c, Attempts.exactly(expectedAttempts), deliveredOnLast);
    }

    private void assertUploadStartedButNotDelivered(ConfiguredClient c, Attempts attempts,
                                                    long deliveredOnLast) {
        mockServer().awaitExchangeCount(attempts.max(), S3Server.Inclusion.SETTLED,
                ABORT_SETTLE_MILLIS);
        if (!attempts.exact()) {
            awaitWireQuiescence();
        }
        List<CapturedExchange> exchanges = mockServer().exchanges();
        assertThat(attempts.contains(exchanges.size()))
                .as(() -> "expected " + attempts + " attempt(s) on the wire, saw " + exchanges.size()
                        + ":\n" + render(exchanges.stream().map(CapturedExchange::request).collect(Collectors.toList())))
                                .isTrue();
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

    private static Attempts shortBodyAttempts(ConfiguredClient c) {
        HttpClient.Type type = c.value(HttpClientFeature.class);
        if (type == HttpClient.Type.AWS_CRT_ASYNC) {
            return Attempts.exactly(1);
        }
        if (type == HttpClient.Type.CRT_CREATE) {
            return Attempts.exactly(0);
        }
        return new Attempts(0, 1);
    }

    private static final class Attempts {
        private final int min;
        private final int max;

        private Attempts(int min, int max) {
            this.min = min;
            this.max = max;
        }

        static Attempts exactly(int count) {
            return new Attempts(count, count);
        }

        boolean exact() {
            return min == max;
        }

        boolean contains(int count) {
            return count >= min && count <= max;
        }

        @Override
        public String toString() {
            return exact() ? Integer.toString(min) : min + "-" + max;
        }

        public int min() {
            return min;
        }

        public int max() {
            return max;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            Attempts that = (Attempts) o;
            return min == that.min
                   && max == that.max;
        }

        @Override
        public int hashCode() {
            int result = 0;
            result = 31 * result + Integer.hashCode(min);
            result = 31 * result + Integer.hashCode(max);
            return result;
        }
    }

}
