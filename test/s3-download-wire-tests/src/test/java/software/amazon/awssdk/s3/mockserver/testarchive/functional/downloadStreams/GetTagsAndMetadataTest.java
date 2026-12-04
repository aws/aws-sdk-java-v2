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

package software.amazon.awssdk.s3.mockserver.testarchive.functional.downloadStreams;


import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.CrtCreate;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.NettyNio;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.StoredObject;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.Downloads;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.utils.ImmutableMap;

public class GetTagsAndMetadataTest extends S3TestBase {

    private static final String KEY = "download-streams/tags-and-metadata";
    private static final int EIGHT_MIB = 8 * 1024 * 1024;

    private static final Map<String, String> TAGS = ImmutableMap.of("project", "mockserver", "stage", "four");
    private static final Map<String, String> METADATA = ordered("origin", "mockserver", "Mixed-Case", "kept");
    private static final Map<String, String> METADATA_AS_READ = ordered("origin", "mockserver", "mixed-case", "kept");

    private static final StoredObject OBJECT =
            StoredObject.multipartCrc32Composite(3 * EIGHT_MIB, EIGHT_MIB).withTags(TAGS).withMetadata(METADATA);

    static Stream<Arguments> asyncClientsWithMultipart() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, NettyNio.class, CrtCreate.class)
                .feature(MultipartFeature.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("asyncClientsWithMultipart")
    void getObject_toBytesOnEveryAsyncClient_reportsTagCountAndMetadata(ClientConfig config) throws Exception {
        ConfiguredClient c = client(config);
        GetMockResponders.register(mockServer(), KEY, OBJECT);
        ResponseBytes<GetObjectResponse> bytes = FutureWait.await(c.asyncClient().getObject(b -> b.bucket(bucket()).key(KEY),
                AsyncResponseTransformer.toBytes()));
        assertThat(bytes.asByteArray()).as("the object's bytes").isEqualTo(OBJECT.payload().toByteArray());
        assertReported(c, bytes.response());
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("asyncClientsWithMultipart")
    void getObject_toFileOnEveryAsyncClient_reportsTagCountAndMetadata(ClientConfig config) throws Exception {
        ConfiguredClient c = client(config);
        GetMockResponders.register(mockServer(), KEY, OBJECT);
        Path file = Downloads.freshFile("mockserver-get-tags-");
        try {
            GetObjectResponse response = FutureWait.await(c.asyncClient().getObject(b -> b.bucket(bucket()).key(KEY),
                    AsyncResponseTransformer.toFile(file)));
            assertThat(Payload.of(Files.readAllBytes(file)).sha256()).as("the object's bytes")
                    .isEqualTo(OBJECT.payload().sha256());
            assertReported(c, response);
        } finally {
            Payload.deleteQuietly(file);
        }
    }

    private static Map<String, String> ordered(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    private void assertReported(ConfiguredClient c, GetObjectResponse response) {
        awaitWireQuiescence();
        int gets = mockServer().requestsMatching(S3RequestFilters.getObject()).size();
        boolean splits = isManagedCrt(c.asyncClient()) || c.value(MultipartFeature.class) != null;
        if (splits) {
            assertThat(gets).as(() -> "the premise: this client splits a 24 MiB read, saw " + gets + " GET(s)").isGreaterThan(1);
        } else {
            assertThat(gets).as("a plain client reads in one GET").isEqualTo(1);
        }
        assertThat(response.tagCount()).as("the response reports the object's tag count").isEqualTo(Integer.valueOf(TAGS.size()));
        assertThat(response.metadata()).as("the response reports the object's user metadata").isEqualTo(METADATA_AS_READ);
        assertSettledRequestCount(mockServer().requestCount());
    }
}
