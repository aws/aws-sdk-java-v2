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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscription;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.AllAsyncNonCrt;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.Payloads;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

public class AsyncPutBodyTest extends S3TestBase {

    private static final String KEY = "mockserver-test-key";

    private static final int SMALL_SIZE = 100;
    private static final int LARGE_SIZE = 16 * 1024 * 1024;
    private static final int DEFAULT_SIZE = 100;

    static Stream<Arguments> putSweep() {
        return Sweep.clients()
                .group(HttpClientFeature.class, AllAsyncNonCrt.class)
                .with(Payloads.sizes(SMALL_SIZE, LARGE_SIZE))
                .arguments();
    }

    static Stream<Arguments> withinReadLimitSweep() {
        return Sweep.clients()
                .group(HttpClientFeature.class, AllAsyncNonCrt.class)
                .with(Payloads.sizes(SMALL_SIZE))
                .arguments();
    }

    static Stream<Arguments> pastReadLimitSweep() {
        return Sweep.clients()
                .group(HttpClientFeature.class, AllAsyncNonCrt.class)
                .with(Payloads.sizes(LARGE_SIZE))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("putSweep")
    void putObject_fromStringBody_sendsPayloadAndReplaysOnRetry(ClientConfig config, int payloadSize) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        Payload payload = payload(payloadSize);
        runBodyTest(s3, () -> AsyncRequestBody.fromString(payload.asString()), payload);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("putSweep")
    void putObject_fromBytesBody_sendsPayloadAndReplaysOnRetry(ClientConfig config, int payloadSize) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        Payload payload = payload(payloadSize);
        runBodyTest(s3, () -> AsyncRequestBody.fromBytes(payload.toByteArray()), payload);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("putSweep")
    void putObject_fromByteBufferBody_sendsPayloadAndReplaysOnRetry(ClientConfig config, int payloadSize) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        Payload payload = payload(payloadSize);
        runBodyTest(s3, () -> AsyncRequestBody.fromByteBuffer(payload.toByteBuffer()), payload);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("putSweep")
    void putObject_fromRemainingByteBufferBody_sendsRemainingBytesAndReplaysOnRetry(ClientConfig config, int payloadSize) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        Payload payload = payload(payloadSize);
        byte[] prefix = "JUNK".getBytes(StandardCharsets.UTF_8);
        byte[] payloadBytes = payload.toByteArray();
        byte[] combined = new byte[prefix.length + payloadBytes.length];
        System.arraycopy(prefix, 0, combined, 0, prefix.length);
        System.arraycopy(payloadBytes, 0, combined, prefix.length, payloadBytes.length);

        runBodyTest(s3, () -> {
            ByteBuffer buffer = ByteBuffer.wrap(combined);
            buffer.position(prefix.length);
            return AsyncRequestBody.fromRemainingByteBuffer(buffer);
        }, payload);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("withinReadLimitSweep")
    void putObject_fromInputStreamBody_sendsPayloadAndReplaysOnRetry(ClientConfig config, int payloadSize) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        Payload payload = payload(payloadSize);
        runBodyTest(s3,
                () -> AsyncRequestBody.fromInputStream(
                        payload.newInputStream(), (long) payload.size(),
                        java.util.concurrent.ForkJoinPool.commonPool()),
                payload);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("pastReadLimitSweep")
    void putObject_fromInputStreamBodyPastReadLimit_failsRetry(ClientConfig config, int payloadSize) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        Payload payload = payload(payloadSize);
        CannedResponses.inOrder(mockServer(), Response.builder().statusCode(500).build(), okResponse());

        ExecutionException thrown = expectThrows(ExecutionException.class,
                () -> FutureWait.await(s3.putObject(putRequest(), AsyncRequestBody.fromInputStream(
                        payload.newInputStream(), (long) payload.size(), ForkJoinPool.commonPool()))));
        assertThat(thrown).as(() -> "the stream's reset failure as the root cause of " + thrown)
                .hasRootCauseInstanceOf(IOException.class)
                .hasRootCauseMessage("Resetting to invalid mark");
        assertOnlyTheFirstAttemptCarriedTheBody(payload);
    }

    static Stream<Arguments> putObject_fromPublisherWithoutLength_isRejectedClientSide() {
        return Sweep.clients()
                .group(HttpClientFeature.class, AllAsyncNonCrt.class)
                .with(Payloads.sizes(DEFAULT_SIZE))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_fromPublisherWithoutLength_isRejectedClientSide(ClientConfig config, int payloadSize) {
        S3AsyncClient s3 = asyncClient(config);
        Payload payload = payload(payloadSize);
        ExecutionException thrown = expectThrows(ExecutionException.class,
                () -> FutureWait.await(s3.putObject(r -> r.bucket(bucket()).key(KEY),
                        AsyncRequestBody.fromPublisher(singleBufferPublisher(payload.toByteArray())))));
        assertThat(thrown.getCause()).isInstanceOf(SdkClientException.class);
        assertThat(thrown.getCause().getMessage())
                .as(() -> "expected a Content-Length rejection, was: " + thrown.getCause().getMessage())
                .contains("Content-Length header must be specified");
        assertThat(mockServer().requestCount()).as("a client-side rejection must not put anything on the wire").isEqualTo(0);
        mockServer().clearExchanges();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("putSweep")
    void putObject_fromByteBuffersBody_sendsPayloadAndReplaysOnRetry(ClientConfig config, int payloadSize) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        Payload payload = payload(payloadSize);
        byte[] p = payload.toByteArray();
        int mid = p.length / 2;
        byte[] first = java.util.Arrays.copyOfRange(p, 0, mid);
        byte[] second = java.util.Arrays.copyOfRange(p, mid, p.length);
        runBodyTest(s3,
                () -> AsyncRequestBody.fromByteBuffers(ByteBuffer.wrap(first), ByteBuffer.wrap(second)),
                payload);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("putSweep")
    void putObject_fromFileBody_sendsPayloadAndReplaysOnRetry(ClientConfig config, int payloadSize) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        Payload payload = payload(payloadSize);
        Path tempFile = payload.writeToTempFile("mockserver-async-put-body-");
        try {
            runBodyTest(s3, () -> AsyncRequestBody.fromFile(tempFile), payload);
        } finally {
            Payload.deleteQuietly(tempFile);
        }
    }

    static Stream<Arguments> putObject_emptyBody_sendsEmptyBodyAndReplaysOnRetry() {
        return Sweep.clients()
                .group(HttpClientFeature.class, AllAsyncNonCrt.class)
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_emptyBody_sendsEmptyBodyAndReplaysOnRetry(ClientConfig config) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        runBodyTest(s3, AsyncRequestBody::empty, Payload.ofSize(0));
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("putSweep")
    void putObject_pathOverload_sendsPayloadAndReplaysOnRetry(ClientConfig config, int payloadSize) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        Payload payload = payload(payloadSize);
        Path tempFile = payload.writeToTempFile("mockserver-async-put-body-path-");
        try {
            CannedResponses.inOrder(mockServer(), okResponse());
            FutureWait.await(s3.putObject(putRequest(), tempFile));
            List<CapturedRequest> normal = mockServer().takeRequests();
            assertThat(normal.size()).as(() -> "expected one request, saw:\n" + render(normal)).isEqualTo(1);
            assertBody(normal.get(0), payload);

            CannedResponses.inOrder(mockServer(), Response.builder().statusCode(500).build(), okResponse());
            FutureWait.await(s3.putObject(putRequest(), tempFile));
            List<CapturedRequest> retried = mockServer().takeRequests();
            assertThat(retried.size()).as(() -> "expected two requests on retry, saw:\n" + render(retried)).isEqualTo(2);
            for (CapturedRequest req : retried) {
                assertBody(req, payload);
            }
        } finally {
            Payload.deleteQuietly(tempFile);
        }
    }

    private void runBodyTest(S3AsyncClient client, Supplier<AsyncRequestBody> bodyFactory, Payload payload) throws Exception {
        CannedResponses.inOrder(mockServer(), okResponse());
        FutureWait.await(client.putObject(putRequest(), bodyFactory.get()));
        List<CapturedRequest> normal = mockServer().takeRequests();
        assertThat(normal.size()).as(() -> "expected one request, saw:\n" + render(normal)).isEqualTo(1);
        assertBody(normal.get(0), payload);

        CannedResponses.inOrder(mockServer(), Response.builder().statusCode(500).build(), okResponse());
        FutureWait.await(client.putObject(putRequest(), bodyFactory.get()));
        List<CapturedRequest> retried = mockServer().takeRequests();
        assertThat(retried.size()).as(() -> "expected two requests on retry, saw:\n" + render(retried)).isEqualTo(2);
        for (CapturedRequest req : retried) {
            assertBody(req, payload);
        }
    }

    private static Publisher<ByteBuffer> singleBufferPublisher(byte[] bytes) {
        return subscriber -> subscriber.onSubscribe(new Subscription() {
            private boolean delivered;

            @Override
            public void request(long n) {
                if (!delivered && n > 0) {
                    delivered = true;
                    subscriber.onNext(ByteBuffer.wrap(bytes));
                    subscriber.onComplete();
                }
            }

            @Override
            public void cancel() {
            }
        });
    }

    private static Response okResponse() {
        return Response.builder()
                .addHeader("ETag", "\"d41d8cd98f00b204e9800998ecf8427e\"")
                .build();
    }

    private PutObjectRequest putRequest() {
        return PutObjectRequest.builder().bucket(bucket()).key(KEY).build();
    }

    private static void assertBody(CapturedRequest req, Payload payload) {
        String length = req.headers().containsKey("x-amz-decoded-content-length")
                ? req.header("x-amz-decoded-content-length")
                : req.header("content-length");
        assertThat(Long.parseLong(length)).as("content length on the wire").isEqualTo(payload.size());
        assertThat(req.fullBodyLength()).as("full body length on the wire").isEqualTo(payload.size());
        if (payload.size() == 0) {
            return;
        }
        assertThat(req.fullBodyDigest()).as("request body digest on the wire").isEqualTo(payload.sha256());
    }

    private static String render(List<CapturedRequest> requests) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < requests.size(); i++) {
            sb.append("--- request ").append(i).append(" ---\n").append(requests.get(i)).append('\n');
        }
        return sb.toString();
    }

    private void assertOnlyTheFirstAttemptCarriedTheBody(Payload payload) {
        awaitWireQuiescence();
        List<CapturedExchange> exchanges = mockServer().exchanges();
        assertThat(exchanges).as("attempts on the wire").isNotEmpty();
        assertBody(exchanges.get(0).request(), payload);
        assertThat(exchanges.get(0).settled()).as("the first attempt was answered").isTrue();
        for (CapturedExchange later : exchanges.subList(1, exchanges.size())) {
            assertThat(later.request().fullBodyLength()).as("body bytes of a later attempt").isEqualTo(0);
            assertThat(later.requestAborted()).as(() -> "a later attempt ends aborted, was " + later.state()).isTrue();
        }
        assertTotalRequests(exchanges.size());
    }
}
