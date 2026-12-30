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

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.async.BlockingOutputStreamAsyncRequestBody;
import software.amazon.awssdk.core.client.config.SdkAdvancedAsyncClientOption;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.s3.mockserver.client.ClientBuilder;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedBody;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.MockResponder;
import software.amazon.awssdk.s3.mockserver.server.Request;
import software.amazon.awssdk.s3.mockserver.server.RequestMatchers;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.GatedResponder;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.utils.CancellableOutputStream;

public class AsyncPutUnknownLengthCancelTest extends S3TestBase {

    private static final int PART = 8 * 1024 * 1024;

    private static final int MEBIBYTE = 1024 * 1024;

    private static final Duration WAIT = Duration.ofSeconds(60);

    private static final String KEY = "upload-streams/unknown-length-cancel";

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#nettyNioAndAwsCrtAsync")
    void putObject_unknownLengthCancelledBetweenParts_sendsOneAbortMultipartUpload(ClientConfig config) throws Exception {
        ConfiguredClient c = client(config);
        PutMpuMockResponders.registerMultipartUpload(mockServer());

        List<CapturedExchange> wire = cancelAfterTwoParts(c, null);

        assertThat(wire.stream().filter(e -> S3RequestFilters.createMultipartUpload().test(e.request())).count())
                .as(() -> "CreateMultipartUpload: " + describe(wire)).isEqualTo(1);
        List<CapturedExchange> parts = parts(wire);
        assertThat(partNumbers(parts)).as(() -> "UploadPart: " + describe(wire))
                .containsExactly("1", "2");
        String uploadId = parts.get(0).request().queryParameter("uploadId");
        assertThat(uploadId).as("the parts name the upload").isNotNull();
        for (CapturedExchange part : parts) {
            assertThat(part.response().statusCode()).as(() -> "part answered: " + describe(wire)).isEqualTo(200);
            assertThat(part.request().queryParameter("uploadId")).as("both parts belong to one upload").isEqualTo(uploadId);
            assertThat(part.request().header("x-amz-decoded-content-length")).as("each part carries 8 MiB")
                    .isEqualTo(Integer.toString(PART));
        }
        List<CapturedExchange> aborts = wire.stream()
                .filter(e -> S3RequestFilters.abortMultipartUpload().test(e.request()))
                .collect(Collectors.toList());
        assertThat(aborts.size()).as(() -> "AbortMultipartUpload after the cancel: " + describe(wire)).isEqualTo(1);
        assertThat(aborts.get(0).request().queryParameter("uploadId")).as("the abort names the upload").isEqualTo(uploadId);
        assertThat(count(wire, S3RequestFilters.completeMultipartUpload())).as(() -> "CompleteMultipartUpload: " + describe(wire))
                .isEqualTo(0);
        assertThat(wire.size()).as(() -> "CreateMultipartUpload, two parts and the abort, nothing else: " + describe(wire))
                .isEqualTo(4);
        assertSettledRequestCount(4);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#nettyNioAndAwsCrtAsync")
    void putObject_unknownLengthCancelledWithPartInFlight_sendsOneAbortMultipartUpload(ClientConfig config) throws Exception {
        ConfiguredClient c = client(config);
        Predicate<Request> partTwo = RequestMatchers.method("PUT").and(RequestMatchers.pathContains("partNumber=2"));
        MockResponder answerPart = new MockResponder() {
            @Override
            public boolean matches(Request request) {
                return true;
            }

            @Override
            public Response respond(Request request, byte[] body) {
                return respond(request, CapturedBody.of(body));
            }

            @Override
            public Response respond(Request request, CapturedBody body) {
                return PutMpuMockResponders.uploadPart(request, body);
            }
        };
        List<CapturedExchange> wire;
        try (GatedResponder held = GatedResponder.register(mockServer(), partTwo, answerPart)) {
            PutMpuMockResponders.registerMultipartUpload(mockServer());
            wire = cancelAfterTwoParts(c, held);
        }

        List<CapturedExchange> parts = parts(wire);
        String uploadId = parts.get(0).request().queryParameter("uploadId");
        assertThat(uploadId).as("the parts name the upload").isNotNull();
        List<CapturedExchange> aborts = wire.stream()
                .filter(e -> S3RequestFilters.abortMultipartUpload().test(e.request()))
                .collect(Collectors.toList());
        assertThat(aborts.size()).as(() -> "AbortMultipartUpload after the cancel: " + describe(wire)).isEqualTo(1);
        assertThat(aborts.get(0).request().queryParameter("uploadId")).as("the abort names the upload").isEqualTo(uploadId);
        assertThat(count(wire, S3RequestFilters.completeMultipartUpload())).as(() -> "CompleteMultipartUpload: " + describe(wire))
                .isEqualTo(0);
        assertThat(partNumbers(parts)).as(() -> "UploadPart: " + describe(wire))
                .containsExactly("1", "2");
        assertSettledRequestCount(4);
    }

    private List<CapturedExchange> cancelAfterTwoParts(ConfiguredClient c, GatedResponder held) throws Exception {
        byte[] bytes = Payload.of(97, 2 * PART).toByteArray();
        ThreadLocal<Boolean> ranAPartsAfterExecution = new ThreadLocal<>();
        CountDownLatch twoPartsComplete = new CountDownLatch(2);
        ExecutorService completions = Executors.newFixedThreadPool(4);
        Executor countingCompletions = task -> completions.execute(() -> {
            try {
                task.run();
            } finally {
                if (ranAPartsAfterExecution.get() != null) {
                    ranAPartsAfterExecution.remove();
                    twoPartsComplete.countDown();
                }
            }
        });
        ExecutionInterceptor partCompletions = new ExecutionInterceptor() {
            @Override
            public void afterExecution(Context.AfterExecution context, ExecutionAttributes attributes) {
                if (context.request() instanceof UploadPartRequest) {
                    ranAPartsAfterExecution.set(Boolean.TRUE);
                }
            }
        };
        ClientBuilder builder = clientBuilder(c.value(HttpClientFeature.class));
        builder.overrideConfig().addExecutionInterceptor(partCompletions);
        builder.asyncClient().multipartEnabled(true)
               .multipartConfiguration(m -> m.thresholdInBytes((long) PART).minimumPartSizeInBytes((long) PART))
               .asyncConfiguration(a -> a.advancedOption(SdkAdvancedAsyncClientOption.FUTURE_COMPLETION_EXECUTOR,
                       countingCompletions));
        CancellableOutputStream out = null;
        try (S3AsyncClient s3 = builder.buildAsync()) {
            BlockingOutputStreamAsyncRequestBody body = AsyncRequestBody.forBlockingOutputStream(null);
            CompletableFuture<PutObjectResponse> upload = s3.putObject(p -> p.bucket(bucket()).key(KEY), body);
            out = body.outputStream();
            for (int offset = 0; offset < bytes.length; offset += MEBIBYTE) {
                out.write(bytes, offset, MEBIBYTE);
            }
            if (held == null) {
                assertThat(twoPartsComplete.await(WAIT.getSeconds(), TimeUnit.SECONDS))
                        .as(() -> "both parts are complete: " + describe(mockServer().exchanges())).isTrue();
            } else {
                assertThat(held.awaitHeld(1, WAIT)).as(() -> "part 2 is held at the wire: " + describe(mockServer().exchanges()))
                        .isTrue();
            }

            assertThat(upload.cancel(true)).as("the cancel takes effect").isTrue();
            if (held != null) {
                held.release();
            }
            expectThrows(CancellationException.class, () -> FutureWait.await(upload));
            assertThat(upload.isCancelled()).as("the returned future stays cancelled").isTrue();
            awaitWireQuiescence();
        } finally {
            if (held != null) {
                held.release();
            }
            if (out != null) {
                out.cancel();
            }
            completions.shutdown();
        }
        awaitStopped(completions);
        awaitWireQuiescence();
        return mockServer().exchanges();
    }

    private static void awaitStopped(ExecutorService completions) throws InterruptedException {
        if (mockTransportRun()) {
            completions.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
            return;
        }
        if (!completions.awaitTermination(WAIT.getSeconds(), TimeUnit.SECONDS)) {
            List<Runnable> queued = completions.shutdownNow();
            throw new AssertionError("the test's future-completion executor is still running after " + WAIT
                    + "; " + queued.size() + " queued tasks cancelled: " + queued);
        }
    }

    private static List<CapturedExchange> parts(List<CapturedExchange> wire) {
        List<CapturedExchange> parts = new ArrayList<>();
        for (CapturedExchange e : wire) {
            if (S3RequestFilters.uploadPart().test(e.request())) {
                parts.add(e);
            }
        }
        parts.sort(Comparator.comparing(e -> e.request().queryParameter("partNumber")));
        return parts;
    }

    private static List<String> partNumbers(List<CapturedExchange> parts) {
        return parts.stream().map(e -> e.request().queryParameter("partNumber")).collect(Collectors.toList());
    }

    private static long count(List<CapturedExchange> wire, Predicate<CapturedRequest> filter) {
        return wire.stream().filter(e -> filter.test(e.request())).count();
    }

    private static String describe(List<CapturedExchange> wire) {
        return wire.stream()
                .map(e -> e.request().method() + " " + e.request().path() + " -> "
                        + (e.response() == null ? "none" : Integer.toString(e.response().statusCode())))
                .collect(Collectors.joining(", ", "[", "]"));
    }
}
