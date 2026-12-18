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
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.async.BufferedSplittableAsyncRequestBody;
import software.amazon.awssdk.s3.mockserver.client.ClientBuilder;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;

public class AsyncPutBufferSmallerThanPartTest extends S3TestBase {

    private static final int PART = 8 * 1024 * 1024;

    private static final Duration WAIT = Duration.ofSeconds(60);

    private static final String KEY = "upload-streams/buffer-smaller-than-part";

    private static final String EXPECTED_BUCKET_OWNER = "111122223333";

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#nettyNioAndAwsCrtAsync")
    void putObject_bufferAsLargeAsPart_completesUpload(ClientConfig config) throws Exception {
        ConfiguredClient c = client(config);
        PutMpuMockResponders.registerMultipartUpload(mockServer());
        byte[] bytes = Payload.of(47, 2 * PART).toByteArray();

        AsyncRequestBody publisher = AsyncRequestBody.fromPublisher(AsyncRequestBody.fromBytes(bytes));
        uploadAndExpectCompletion(c, publisher, p -> p.contentLength(2L * PART));

        AsyncRequestBody buffered = BufferedSplittableAsyncRequestBody.builder()
                                                                      .asyncRequestBody(AsyncRequestBody.fromBytes(bytes))
                                                                      .bufferBeforeSend(true)
                                                                      .build();
        uploadAndExpectCompletion(c, buffered, Function.identity());
    }

    private void uploadAndExpectCompletion(ConfiguredClient c, AsyncRequestBody body,
                                           Function<PutObjectRequest.Builder, PutObjectRequest.Builder> request)
            throws Exception {
        try (S3AsyncClient s3 = multipartClient(c, PART)) {
            PutObjectResponse response = s3.putObject(putRequest(request), body).get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
            assertThat(response).as("the upload completes with a response").isNotNull();
            awaitWireQuiescence();
        }
        List<CapturedExchange> wire = mockServer().exchanges();
        assertThat(count(wire, S3RequestFilters.createMultipartUpload())).as(() -> "CreateMultipartUpload: " + describe(wire))
                .isEqualTo(1);
        List<CapturedExchange> parts = wire.stream()
                .filter(e -> S3RequestFilters.uploadPart().test(e.request()))
                .collect(Collectors.toList());
        assertThat(parts.size()).as(() -> "UploadPart: " + describe(wire)).isEqualTo(2);
        String uploadId = parts.get(0).request().queryParameter("uploadId");
        assertThat(uploadId).as("the parts name the upload").isNotNull();
        for (CapturedExchange part : parts) {
            assertThat(part.request().queryParameter("uploadId")).as("both parts belong to one upload").isEqualTo(uploadId);
            assertThat(part.request().header("x-amz-decoded-content-length")).as("each part carries 8 MiB")
                    .isEqualTo(Integer.toString(PART));
        }
        assertThat(count(wire, S3RequestFilters.completeMultipartUpload())).as(() -> "CompleteMultipartUpload: " + describe(wire))
                .isEqualTo(1);
        assertThat(count(wire, S3RequestFilters.abortMultipartUpload())).as(() -> "AbortMultipartUpload: " + describe(wire))
                .isEqualTo(0);
        assertSettledRequestCount(4);
    }

    private PutObjectRequest putRequest(Function<PutObjectRequest.Builder, PutObjectRequest.Builder> request) {
        return request.apply(PutObjectRequest.builder()
                                             .bucket(bucket())
                                             .key(KEY)
                                             .expectedBucketOwner(EXPECTED_BUCKET_OWNER))
                      .build();
    }

    private S3AsyncClient multipartClient(ConfiguredClient c, long bufferSize) {
        ClientBuilder builder = clientBuilder(c.value(HttpClientFeature.class));
        builder.asyncClient().multipartEnabled(true)
               .multipartConfiguration(m -> m.thresholdInBytes((long) PART)
                                             .minimumPartSizeInBytes((long) PART)
                                             .apiCallBufferSizeInBytes(bufferSize));
        return builder.buildAsync();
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
