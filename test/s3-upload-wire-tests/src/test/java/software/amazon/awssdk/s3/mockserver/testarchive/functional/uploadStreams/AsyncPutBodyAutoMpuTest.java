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
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.AllAsync;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature.EnabledDefault;
import software.amazon.awssdk.s3.mockserver.server.RequestMatchers;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuVerifiers;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.Payloads;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

public class AsyncPutBodyAutoMpuTest extends S3TestBase {

    private static final String KEY = "async-put-body-auto-mpu";

    private static final int SMALL_SIZE = 64 * 1024;
    private static final int LARGE_SIZE = 8 * 1024 * 1024 + 1024;

    private static final int MPU_THRESHOLD = 8 * 1024 * 1024;

    private static final boolean STREAM_ONCE = false;
    private static final boolean RE_READABLE = true;

    static Stream<Arguments> autoMpuSweep() {
        return Sweep.clients()
                .group(HttpClientFeature.class, AllAsync.class)
                .feature(MultipartFeature.class, EnabledDefault.class)
                .with(Payloads.sizes(SMALL_SIZE, LARGE_SIZE))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("autoMpuSweep")
    void putObject_fromBytesWithRetryOnAutoMpu_uploadsPayload(ClientConfig config, int payloadSize) throws Exception {
        ConfiguredClient c = client(config);
        Payload payload = payload(payloadSize);
        run(c, AsyncRequestBody.fromBytes(payload.toByteArray()), payload, RE_READABLE);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("autoMpuSweep")
    void putObject_fromStringWithRetryOnAutoMpu_uploadsPayload(ClientConfig config, int payloadSize) throws Exception {
        ConfiguredClient c = client(config);
        Payload payload = payload(payloadSize);
        run(c, AsyncRequestBody.fromString(payload.asString()), payload, RE_READABLE);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("autoMpuSweep")
    void putObject_fromByteBufferWithRetryOnAutoMpu_uploadsPayload(ClientConfig config, int payloadSize) throws Exception {
        ConfiguredClient c = client(config);
        Payload payload = payload(payloadSize);
        run(c, AsyncRequestBody.fromByteBuffer(payload.toByteBuffer()), payload, RE_READABLE);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("autoMpuSweep")
    void putObject_fromInputStreamWithRetryOnAutoMpu_failsLargePartRetryOnPlainClients(ClientConfig config, int payloadSize) throws Exception {
        ConfiguredClient c = client(config);
        Payload payload = payload(payloadSize);
        run(c, AsyncRequestBody.fromInputStream(
                payload.newInputStream(), (long) payload.size(),
                java.util.concurrent.ForkJoinPool.commonPool()), payload, STREAM_ONCE);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("autoMpuSweep")
    void putObject_fromByteBuffersWithRetryOnAutoMpu_uploadsPayload(ClientConfig config, int payloadSize) throws Exception {
        ConfiguredClient c = client(config);
        Payload payload = payload(payloadSize);
        byte[] p = payload.toByteArray();
        int mid = p.length / 2;
        run(c, AsyncRequestBody.fromByteBuffers(
                ByteBuffer.wrap(java.util.Arrays.copyOfRange(p, 0, mid)),
                ByteBuffer.wrap(java.util.Arrays.copyOfRange(p, mid, p.length))), payload, RE_READABLE);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("autoMpuSweep")
    void putObject_fromFileWithRetryOnAutoMpu_uploadsPayload(ClientConfig config, int payloadSize) throws Exception {
        ConfiguredClient c = client(config);
        Payload payload = payload(payloadSize);
        Path tempFile = payload.writeToTempFile("mockserver-async-auto-mpu-");
        try {
            run(c, AsyncRequestBody.fromFile(tempFile), payload, RE_READABLE);
        } finally {
            Payload.deleteQuietly(tempFile);
        }
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("autoMpuSweep")
    void putObject_pathOverloadWithRetryOnAutoMpu_uploadsPayload(ClientConfig config, int payloadSize) throws Exception {
        ConfiguredClient c = client(config);
        Payload payload = payload(payloadSize);
        Path tempFile = payload.writeToTempFile("mockserver-async-auto-mpu-path-");
        try {
            registerRespondersFailingFirstPut();
            Throwable failure = runUpload(c.asyncClient(), tempFile);
            assertUpload(payload, isManagedCrt(c.asyncClient()), RE_READABLE, failure);
        } finally {
            Payload.deleteQuietly(tempFile);
        }
    }

    private void run(ConfiguredClient c, AsyncRequestBody body, Payload payload, boolean reReadable) throws Exception {
        registerRespondersFailingFirstPut();
        Throwable failure = runUpload(c.asyncClient(), body);
        assertUpload(payload, isManagedCrt(c.asyncClient()), reReadable, failure);
    }

    private Throwable runUpload(S3AsyncClient client, Object body) throws Exception {
        PutObjectRequest req = PutObjectRequest.builder().bucket(bucket()).key(KEY).build();
        try {
            if (body instanceof Path) {
                FutureWait.await(client.putObject(req, (Path) body));
            } else {
                FutureWait.await(client.putObject(req, (AsyncRequestBody) body));
            }
            return null;
        } catch (ExecutionException e) {
            return e.getCause();
        }
    }

    private void registerRespondersFailingFirstPut() {
        AtomicBoolean failed = new AtomicBoolean(false);
        mockServer().enqueueResponder(
                RequestMatchers.method("PUT"),
                (req, body) -> failed.compareAndSet(false, true)
                        ? Response.builder().status(500).build()
                        : Response.builder().header("ETag", "\"etag\"").build());
        PutMpuMockResponders.registerAll(mockServer());
    }

    private void assertUpload(Payload payload, boolean managedCrt, boolean reReadable, Throwable failure) {
        PutMpuVerifiers.awaitQuiescence(mockServer());

        if (payload.size() < MPU_THRESHOLD) {
            assertNoFailure(failure, "the retried PutObject reaches the caller as a response");
            PutMpuVerifiers.assertSimplePut(mockServer(), payload, 2);
        } else if (managedCrt || reReadable) {
            assertNoFailure(failure, "the completed multipart upload reaches the caller as a response");
            PutMpuVerifiers.assertMultipartUpload(mockServer(), payload);
        } else {
            assertThat(failure).as("the caller's future fails with a client-side exception")
                    .isInstanceOf(SdkClientException.class);
            PutMpuVerifiers.assertMultipartOpenedNotCompleted(mockServer(), payload.size());
        }
    }

    private static void assertNoFailure(Throwable failure, String expectation) {
        if (failure != null) {
            throw new AssertionError(expectation + ", but it failed with " + failure, failure);
        }
    }
}
