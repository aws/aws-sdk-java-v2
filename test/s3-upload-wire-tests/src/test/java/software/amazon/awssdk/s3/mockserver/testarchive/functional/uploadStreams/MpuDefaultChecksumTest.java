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

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.All;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.CrtCreate;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature.EnabledDefault;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.StoredObject;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

public class MpuDefaultChecksumTest extends S3TestBase {

    private static final String KEY = "upload-streams/mpu-default-checksum";

    private static final long PART_SIZE = 8 * 1024 * 1024L;
    private static final int PAYLOAD_SIZE = (int) (PART_SIZE + 1024);
    private static final int EXPECTED_PARTS = 2;

    private static byte[] payload() {
        byte[] data = new byte[PAYLOAD_SIZE];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) ('a' + (i % 26));
        }
        return Payload.declare(data);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#nettyNioAndAwsCrtAsyncWithMultipartOn")
    public void putObject_defaultChecksumOnManagedMpu_usesCompositeCrc32(ClientConfig config) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        List<CapturedExchange> parts = defaultMpuChecksumIsCompositeCrc32Common(s3);
        for (CapturedExchange part : parts) {
            assertThat(part.request().header("x-amz-sdk-checksum-algorithm")).isEqualTo("CRC32");
        }
    }

    static Stream<Arguments> putObject_defaultChecksumOnCrtMpu_usesCompositeCrc32WithoutSdkAlgorithmHeader() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, CrtCreate.class)
                .feature(MultipartFeature.class, EnabledDefault.class)
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    public void putObject_defaultChecksumOnCrtMpu_usesCompositeCrc32WithoutSdkAlgorithmHeader(ClientConfig config) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        List<CapturedExchange> parts = defaultMpuChecksumIsCompositeCrc32Common(s3);
        for (CapturedExchange part : parts) {
            assertThat(part.request().headers())
                    .as(() -> "CRT should not send x-amz-sdk-checksum-algorithm, saw: " + part.request().headers())
                    .doesNotContainKey("x-amz-sdk-checksum-algorithm");
        }
    }

    private List<CapturedExchange> defaultMpuChecksumIsCompositeCrc32Common(S3AsyncClient s3) throws Exception {
        PutMpuMockResponders.registerMultipartUpload(mockServer());
        byte[] data = payload();
        StoredObject expected = StoredObject.multipartCrc32Composite(Payload.of(data), (int) PART_SIZE);

        FutureWait.await(s3.putObject(
                PutObjectRequest.builder().bucket(bucket()).key(KEY).build(),
                AsyncRequestBody.fromBytes(data)));

        awaitWireQuiescence();
        List<CapturedExchange> exchanges = mockServer().takeExchanges();

        CapturedExchange create = single(exchanges, "POST", "uploads");
        assertThat(create.request().header("x-amz-checksum-algorithm"))
                .as("SDK should default the MPU checksum algorithm to CRC32").isEqualTo("CRC32");
        assertThat(create.response().header("x-amz-checksum-algorithm")).isEqualTo("CRC32");
        assertThat(create.response().header("x-amz-checksum-type")).as("default MPU checksum is composite, not full-object")
                .isEqualTo("COMPOSITE");

        List<CapturedExchange> parts = exchanges.stream()
                .filter(e -> "PUT".equals(e.request().method())
                        && e.request().queryParameters().containsKey("partNumber"))
                .collect(Collectors.toList());
        assertThat(parts.size()).as("payload should split into parts").isEqualTo(EXPECTED_PARTS);
        for (CapturedExchange part : parts) {
            assertThat(part.request().header("x-amz-trailer")).isEqualTo("x-amz-checksum-crc32");
            int partNumber = Integer.parseInt(part.request().queryParameter("partNumber"));
            assertThat(part.request().trailingHeaders().get("x-amz-checksum-crc32"))
                    .as(() -> "part " + partNumber + " should carry the CRC32 of its bytes in an x-amz-checksum-crc32"
                            + " trailer, saw trailing headers: " + part.request().trailingHeaders())
                    .containsExactly(expected.partChecksum(partNumber));
        }

        CapturedExchange complete = exchanges.stream()
                .filter(e -> "POST".equals(e.request().method())
                        && e.request().queryParameters().containsKey("uploadId"))
                .reduce((a, b) -> b)
                .get();
        String completeBody = new String(complete.response().body(), StandardCharsets.UTF_8);
        assertThat(completeBody).as(() -> "expected composite checksum type in: " + completeBody)
                .contains("<ChecksumType>COMPOSITE</ChecksumType>");
        assertThat(completeBody).as(() -> "expected the composite CRC32 of the two parts in: " + completeBody)
                .contains("<ChecksumCRC32>" + expected.storedChecksum() + "</ChecksumCRC32>");

        return parts;
    }

    private static CapturedExchange single(List<CapturedExchange> exchanges, String method, String queryKey) {
        List<CapturedExchange> matches = exchanges.stream()
                .filter(e -> method.equals(e.request().method())
                        && e.request().queryParameters().containsKey(queryKey))
                .collect(Collectors.toList());
        assertThat(matches.size())
                .as(() -> "expected exactly one " + method + " ?" + queryKey + " request, saw " + summarize(exchanges))
                .isEqualTo(1);
        return matches.get(0);
    }

    private static String summarize(List<CapturedExchange> exchanges) {
        StringBuilder sb = new StringBuilder();
        for (CapturedExchange e : exchanges) {
            CapturedRequest r = e.request();
            sb.append('\n').append(r.method()).append(' ').append(r.path())
                    .append(' ').append(r.queryParameters().keySet());
        }
        return sb.toString();
    }

    static Stream<Arguments> createMultipartUpload_withoutChecksumOnPlainClient_addsNoChecksum() {
        return Sweep.clients()
                .group(HttpClientFeature.class, All.class)
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    public void createMultipartUpload_withoutChecksumOnPlainClient_addsNoChecksum(ClientConfig config) {
        S3Client s3 = syncClient(config);
        PutMpuMockResponders.registerMultipartUpload(mockServer());

        CreateMultipartUploadResponse created = s3.createMultipartUpload(b -> b
                .bucket(bucket()).key(KEY));

        awaitWireQuiescence();
        CapturedExchange create = single(mockServer().takeExchanges(), "POST", "uploads");

        assertThat(create.request().headers()).as(() -> "expected no checksum header, saw: " + create.request().headers())
                .doesNotContainKey("x-amz-checksum-algorithm");
        assertThat(create.request().headers()).as(() -> "expected no checksum header, saw: " + create.request().headers())
                .doesNotContainKey("x-amz-sdk-checksum-algorithm");

        assertThat(create.response().headers()).doesNotContainKey("x-amz-checksum-algorithm");
        assertThat(create.response().headers()).doesNotContainKey("x-amz-checksum-type");
        assertThat(created.checksumAlgorithm()).as("no checksum algorithm in the response model").isNull();
        assertThat(created.checksumType()).as("no checksum type in the response model").isNull();

        String body = new String(xmlBody(create), StandardCharsets.UTF_8);
        assertThat(body).as(() -> "unexpected CreateMPU response body: " + body).contains("<InitiateMultipartUploadResult");
        assertThat(body).as(() -> "expected no checksum element in CreateMPU response: " + body).doesNotContain("<Checksum");
    }

    private static byte[] xmlBody(CapturedExchange exchange) {
        byte[] decoded = exchange.response().decodedBody();
        return decoded != null ? decoded : exchange.response().body();
    }
}
