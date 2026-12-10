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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.AllAsync;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.AllSync;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuVerifiers;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.Payloads;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

public class PutTagsAndMetadataTest extends S3TestBase {

    private static final String KEY = "upload-streams/tags-and-metadata";

    private static final int SMALL = 1024 * 1024;
    private static final int LARGE = 15 * 1024 * 1024;

    static final String TAGGING = "project=mockserver&stage=four";
    static final Map<String, String> METADATA = metadata();
    static final String CONTENT_TYPE = "text/plain";

    private static Map<String, String> metadata() {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("origin", "mockserver");
        metadata.put("note", "tags-and-metadata");
        return metadata;
    }

    static Stream<Arguments> putObject_knownLengthOnAsyncClients_sendsTagsAndMetadataOnWritingRequest() {
        return Sweep.clients()
                .group(HttpClientFeature.class, AllAsync.class)
                .feature(MultipartFeature.class)
                .with(Payloads.sizes(SMALL, LARGE))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_knownLengthOnAsyncClients_sendsTagsAndMetadataOnWritingRequest(ClientConfig config, int payloadSize) throws Exception {
        ConfiguredClient c = client(config);
        Payload payload = payload(payloadSize);
        PutMpuMockResponders.registerAll(mockServer());
        FutureWait.await(c.asyncClient().putObject(this::taggedRequest, AsyncRequestBody.fromBytes(payload.toByteArray())));
        assertCarriedOnce(payload.size() > threshold(c) && multipartCapable(c), payload.size(), partSize(c));
    }

    static Stream<Arguments> putObject_unknownLengthOnAsyncClients_sendsTagsAndMetadataOnWritingRequest() {
        return Sweep.clients()
                .group(HttpClientFeature.class, AllAsync.class)
                .feature(MultipartFeature.class, MultipartFeature.EnabledDefault.class)
                .with(Payloads.sizes(SMALL, LARGE))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_unknownLengthOnAsyncClients_sendsTagsAndMetadataOnWritingRequest(ClientConfig config, int payloadSize) throws Exception {
        ConfiguredClient c = client(config);
        Payload payload = payload(payloadSize);
        PutMpuMockResponders.registerAll(mockServer());
        AsyncRequestBody unknownLength = AsyncRequestBody.fromPublisher(
                AsyncRequestBody.fromBytes(payload.toByteArray()));
        FutureWait.await(c.asyncClient().putObject(this::taggedRequest, unknownLength));
        assertCarriedOnce(payload.size() > threshold(c) || isManagedCrt(c.asyncClient()), payload.size(), partSize(c));
    }

    static Stream<Arguments> putObject_onSyncClients_sendsTagsAndMetadataOnPutObject() {
        return Sweep.clients()
                .group(HttpClientFeature.class, AllSync.class)
                .with(Payloads.sizes(SMALL))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_onSyncClients_sendsTagsAndMetadataOnPutObject(ClientConfig config, int payloadSize) {
        ConfiguredClient c = client(config);
        Payload payload = payload(payloadSize);
        PutMpuMockResponders.registerAll(mockServer());
        c.client().putObject(this::taggedRequest, RequestBody.fromBytes(payload.toByteArray()));
        assertCarriedOnce(false, payload.size(), CRT_PART_SIZE);
    }

    private static final long CRT_PART_SIZE = 8L * 1024 * 1024;

    private static long threshold(ConfiguredClient c) {
        MultipartFeature.Config multipart = c.value(MultipartFeature.class);
        return multipart != null ? multipart.threshold() : CRT_PART_SIZE;
    }

    private static long partSize(ConfiguredClient c) {
        MultipartFeature.Config multipart = c.value(MultipartFeature.class);
        return multipart != null ? multipart.partSize() : CRT_PART_SIZE;
    }

    private void taggedRequest(PutObjectRequest.Builder b) {
        b.bucket(bucket()).key(KEY).tagging(TAGGING).metadata(METADATA).contentType(CONTENT_TYPE);
    }

    private static boolean multipartCapable(ConfiguredClient c) {
        return isManagedCrt(c.asyncClient()) || c.value(MultipartFeature.class) != null;
    }

    private void assertCarriedOnce(boolean multipart, long size, long partSize) {
        PutMpuVerifiers.awaitQuiescence(mockServer());
        List<CapturedRequest> all = mockServer().requests();
        Consumer<CapturedRequest> carries = r -> {
            assertThat(r.headers().get("x-amz-tagging")).as(() -> "the tag set reaches " + describe(r))
                    .containsExactly(TAGGING);
            METADATA.forEach((k, v) -> assertThat(r.headers().get("x-amz-meta-" + k))
                    .as(() -> "x-amz-meta-" + k + " reaches " + describe(r)).containsExactly(v));
            assertThat(r.headers().get("Content-Type")).as(() -> "the Content-Type reaches " + describe(r))
                    .containsExactly(CONTENT_TYPE);
        };
        java.util.function.Predicate<CapturedRequest> isWriter = multipart
                ? S3RequestFilters.createMultipartUpload()
                : S3RequestFilters.simplePut();
        carries.accept(only(isWriter, multipart ? "CreateMultipartUpload" : "PutObject"));
        for (CapturedRequest r : all) {
            if (isWriter.test(r)) {
                continue;
            }
            assertThat(r.headers().get("x-amz-tagging")).as(() -> "no tags on " + describe(r)).isNull();
            assertThat(Collections.singletonList(CONTENT_TYPE))
                    .as(() -> "the caller's Content-Type is not restated on " + describe(r))
                    .isNotEqualTo(r.headers().get("Content-Type"));
            METADATA.keySet().forEach(k -> assertThat(r.headers().get("x-amz-meta-" + k))
                    .as(() -> "no x-amz-meta-" + k + " on " + describe(r)).isNull());
        }
        if (multipart) {
            assertThat(mockServer().requestsMatching(S3RequestFilters.simplePut()).size())
                    .as("a multipart upload sends no PutObject").isEqualTo(0);
        } else {
            assertThat(mockServer().requestsMatching(S3RequestFilters.createMultipartUpload()).size())
                    .as(() -> "a " + SMALL + "-byte upload is not split: " + mockServer().requests()).isEqualTo(0);
        }
        long parts = (size + partSize - 1) / partSize;
        assertSettledRequestCount(multipart ? (int) (parts + 2) : 1);
    }

    private CapturedRequest only(java.util.function.Predicate<CapturedRequest> filter, String operation) {
        List<CapturedRequest> matched = mockServer().requestsMatching(filter);
        assertThat(matched.size()).as(() -> "expected one " + operation + ": " + mockServer().requests()).isEqualTo(1);
        return matched.get(0);
    }

    private static String describe(CapturedRequest r) {
        return r.method() + " " + r.path() + " " + r.queryParameters().keySet();
    }
}
