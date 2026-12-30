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
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.AllSync;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.Payloads;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

public class PutBodyTest extends S3TestBase {

    private static final String KEY = "mockserver-test-key";

    private static final int SMALL_SIZE = 100;
    private static final int LARGE_SIZE = 16 * 1024 * 1024;

    static Stream<Arguments> putSweep() {
        return Sweep.clients()
                .group(HttpClientFeature.class, AllSync.class)
                .with(Payloads.sizes(SMALL_SIZE, LARGE_SIZE))
                .arguments();
    }

    static Stream<Arguments> withinReadLimitSweep() {
        return Sweep.clients()
                .group(HttpClientFeature.class, AllSync.class)
                .with(Payloads.sizes(SMALL_SIZE))
                .arguments();
    }

    static Stream<Arguments> pastReadLimitSweep() {
        return Sweep.clients()
                .group(HttpClientFeature.class, AllSync.class)
                .with(Payloads.sizes(LARGE_SIZE))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("putSweep")
    void putObject_fromStringBody_sendsPayloadAndReplaysOnRetry(ClientConfig config, int payloadSize) {
        S3Client s3 = syncClient(config);
        Payload payload = payload(payloadSize);
        runBodyTest(s3, () -> RequestBody.fromString(payload.asString()), payload);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("putSweep")
    void putObject_fromBytesBody_sendsPayloadAndReplaysOnRetry(ClientConfig config, int payloadSize) {
        S3Client s3 = syncClient(config);
        Payload payload = payload(payloadSize);
        runBodyTest(s3, () -> RequestBody.fromBytes(payload.toByteArray()), payload);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("putSweep")
    void putObject_fromByteBufferBody_sendsPayloadAndReplaysOnRetry(ClientConfig config, int payloadSize) {
        S3Client s3 = syncClient(config);
        Payload payload = payload(payloadSize);
        runBodyTest(s3, () -> RequestBody.fromByteBuffer(payload.toByteBuffer()), payload);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("putSweep")
    void putObject_fromRemainingByteBufferBody_sendsRemainingBytesAndReplaysOnRetry(ClientConfig config, int payloadSize) {
        S3Client s3 = syncClient(config);
        Payload payload = payload(payloadSize);
        byte[] prefix = "JUNK".getBytes(StandardCharsets.UTF_8);
        byte[] payloadBytes = payload.toByteArray();
        byte[] combined = new byte[prefix.length + payloadBytes.length];
        System.arraycopy(prefix, 0, combined, 0, prefix.length);
        System.arraycopy(payloadBytes, 0, combined, prefix.length, payloadBytes.length);

        runBodyTest(s3, () -> {
            ByteBuffer buffer = ByteBuffer.wrap(combined);
            buffer.position(prefix.length);
            return RequestBody.fromRemainingByteBuffer(buffer);
        }, payload);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("withinReadLimitSweep")
    void putObject_fromInputStreamBody_sendsPayloadAndReplaysOnRetry(ClientConfig config, int payloadSize) {
        S3Client s3 = syncClient(config);
        Payload payload = payload(payloadSize);
        runBodyTest(s3,
                () -> RequestBody.fromInputStream(payload.newInputStream(), payload.size()),
                payload);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("pastReadLimitSweep")
    void putObject_fromInputStreamBodyPastReadLimit_failsRetry(ClientConfig config, int payloadSize) {
        S3Client s3 = syncClient(config);
        Payload payload = payload(payloadSize);
        CannedResponses.inOrder(mockServer(), Response.builder().statusCode(500).build(), okResponse());

        RuntimeException thrown = expectThrows(RuntimeException.class,
                () -> s3.putObject(putRequest(), RequestBody.fromInputStream(payload.newInputStream(), payload.size())));
        assertThat(thrown).as(() -> "the stream's reset failure as the root cause of " + thrown)
                .hasRootCauseInstanceOf(IOException.class)
                .hasRootCauseMessage("Resetting to invalid mark");
        assertOnlyTheFirstAttemptCarriedTheBody(payload);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("putSweep")
    void putObject_fromFileBody_sendsPayloadAndReplaysOnRetry(ClientConfig config, int payloadSize) {
        S3Client s3 = syncClient(config);
        Payload payload = payload(payloadSize);
        Path tempFile = payload.writeToTempFile("mockserver-put-body-");
        try {
            runBodyTest(s3, () -> RequestBody.fromFile(tempFile), payload);
        } finally {
            Payload.deleteQuietly(tempFile);
        }
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("putSweep")
    void putObject_fromContentProviderWithLength_sendsPayloadAndReplaysOnRetry(ClientConfig config, int payloadSize) {
        S3Client s3 = syncClient(config);
        Payload payload = payload(payloadSize);
        runBodyTest(s3, () -> RequestBody.fromContentProvider(
                        payload::newInputStream,
                        payload.size(),
                        "application/octet-stream"),
                payload);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("putSweep")
    void putObject_fromContentProviderWithoutLength_sendsPayloadAndReplaysOnRetry(ClientConfig config, int payloadSize) {
        S3Client s3 = syncClient(config);
        Payload payload = payload(payloadSize);
        runBodyTest(s3, () -> {
            ContentStreamProvider provider = payload::newInputStream;
            return RequestBody.fromContentProvider(provider, "application/octet-stream");
        }, payload);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#allSync")
    void putObject_emptyBody_sendsEmptyBodyAndReplaysOnRetry(ClientConfig config) {
        S3Client s3 = syncClient(config);
        runBodyTest(s3, RequestBody::empty, Payload.ofSize(0));
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("putSweep")
    void putObject_pathOverload_sendsPayloadAndReplaysOnRetry(ClientConfig config, int payloadSize) {
        S3Client s3 = syncClient(config);
        Payload payload = payload(payloadSize);
        Path tempFile = payload.writeToTempFile("mockserver-put-body-path-");
        try {
            CannedResponses.inOrder(mockServer(), okResponse());
            s3.putObject(putRequest(), tempFile);
            List<CapturedRequest> normal = mockServer().takeRequests();
            assertThat(normal.size()).as(() -> "expected one request, saw:\n" + render(normal)).isEqualTo(1);
            assertBody(normal.get(0), payload);

            CannedResponses.inOrder(mockServer(), Response.builder().statusCode(500).build(), okResponse());
            s3.putObject(putRequest(), tempFile);
            List<CapturedRequest> retried = mockServer().takeRequests();
            assertThat(retried.size()).as(() -> "expected two requests on retry, saw:\n" + render(retried)).isEqualTo(2);
            for (CapturedRequest req : retried) {
                assertBody(req, payload);
            }
        } finally {
            Payload.deleteQuietly(tempFile);
        }
    }

    private void runBodyTest(S3Client s3, Supplier<RequestBody> bodyFactory, Payload payload) {
        CannedResponses.inOrder(mockServer(), okResponse());
        s3.putObject(putRequest(), bodyFactory.get());
        List<CapturedRequest> normal = mockServer().takeRequests();
        assertThat(normal.size()).as(() -> "expected one request, saw:\n" + render(normal)).isEqualTo(1);
        assertBody(normal.get(0), payload);

        CannedResponses.inOrder(mockServer(), Response.builder().statusCode(500).build(), okResponse());
        s3.putObject(putRequest(), bodyFactory.get());
        List<CapturedRequest> retried = mockServer().takeRequests();
        assertThat(retried.size()).as(() -> "expected two requests on retry, saw:\n" + render(retried)).isEqualTo(2);
        for (CapturedRequest req : retried) {
            assertBody(req, payload);
        }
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
