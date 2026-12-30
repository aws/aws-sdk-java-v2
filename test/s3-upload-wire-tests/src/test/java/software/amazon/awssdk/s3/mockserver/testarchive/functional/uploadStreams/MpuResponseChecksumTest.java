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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.Category;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.ChecksumCalculationFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedResponse;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuVerifiers;
import software.amazon.awssdk.s3.mockserver.testarchive.Dimension;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.Payloads;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.ChecksumAlgorithm;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;

public class MpuResponseChecksumTest extends S3TestBase {

    private static final String KEY = "upload-streams/mpu-response-checksum";

    private static final String EXPECTED_BUCKET_OWNER = "111122223333";

    private static final int PART_SIZE = 8 * 1024 * 1024;

    private static final int TWO_PARTS = PART_SIZE + 1024;

    private static final int THREE_PARTS = 2 * PART_SIZE + 1024;

    private static final int ONE_PUT = 1024 * 1024;

    private static final List<String> ALGORITHMS = Collections.unmodifiableList(
            Arrays.asList("CRC32", "CRC32C", "CRC64NVME", "SHA1", "SHA256"));

    private static final Pattern XML_CHECKSUM =
            Pattern.compile("<Checksum(CRC32C?|CRC64NVME|SHA1|SHA256)>([^<]+)</Checksum\\1>");

    private static final Pattern XML_CHECKSUM_TYPE = Pattern.compile("<ChecksumType>([^<]+)</ChecksumType>");

    private static final Pattern XML_ETAG = Pattern.compile("<ETag>([^<]+)</ETag>");

    public enum RequestChecksum {
        DEFAULT,
        CRC32C_ALGORITHM,
        CALLER_CRC32;

        PutObjectRequest request(String bucket, Payload payload) {
            PutObjectRequest.Builder b = PutObjectRequest.builder().bucket(bucket).key(KEY)
                    .expectedBucketOwner(EXPECTED_BUCKET_OWNER);
            switch (this) {
                case CRC32C_ALGORITHM:
                    b.checksumAlgorithm(ChecksumAlgorithm.CRC32_C);
                    break;
                case CALLER_CRC32:
                    b.checksumCRC32(payload.crc32Base64());
                    break;
                default:
                    break;
            }
            return b.build();
        }

        String expectedAlgorithm(RequestChecksumCalculation calculation) {
            switch (this) {
                case CRC32C_ALGORITHM:
                    return "CRC32C";
                case CALLER_CRC32:
                    return "CRC32";
                default:
                    return calculation == RequestChecksumCalculation.WHEN_REQUIRED ? "CRC64NVME" : "CRC32";
            }
        }

        String expectedMultipartType() {
            return this == CALLER_CRC32 ? "FULL_OBJECT" : "COMPOSITE";
        }

        static Dimension<RequestChecksum> all() {
            return dimension(Arrays.asList(values()));
        }

        static Dimension<RequestChecksum> named() {
            return dimension(Arrays.asList(CRC32C_ALGORITHM, CALLER_CRC32));
        }

        private static Dimension<RequestChecksum> dimension(List<RequestChecksum> values) {
            return Dimension.of("requestChecksum", r -> r.name().toLowerCase(Locale.ROOT), values);
        }
    }

    static Stream<Arguments> putObject_multipartOnJavaClient_returnsTheChecksumOfTheCompletedUpload() {
        return Stream.concat(javaMultipart(ChecksumCalculationFeature.WhenSupported.class, RequestChecksum.all()),
                javaMultipart(ChecksumCalculationFeature.WhenRequired.class, RequestChecksum.named()));
    }

    private static Stream<Arguments> javaMultipart(Class<? extends Category<?>> calculation,
                                                Dimension<RequestChecksum> requestChecksums) {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.NettyNio.class, HttpClientFeature.AwsCrtAsync.class)
                .feature(MultipartFeature.class, MultipartFeature.EnabledDefault.class)
                .feature(ChecksumCalculationFeature.class, calculation)
                .with(requestChecksums)
                .with(Payloads.sizes(TWO_PARTS, THREE_PARTS))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_multipartOnJavaClient_returnsTheChecksumOfTheCompletedUpload(
            ClientConfig config, RequestChecksum requestChecksum, int payloadSize) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        Payload payload = payload(payloadSize);
        PutObjectResponse response = upload(s3, requestChecksum, payload);

        String algorithm = requestChecksum.expectedAlgorithm(config.value(ChecksumCalculationFeature.class));
        String type = requestChecksum.expectedMultipartType();
        CompletedAnswer answer = completedAnswer();
        assertThat(answer.algorithm()).as("the algorithm of the Complete answer, from the request configuration")
                .isEqualTo(algorithm);
        assertThat(answer.type()).as("the checksum type of the Complete answer, from the request configuration")
                .isEqualTo(type);
        assertThat(checksumOf(response, algorithm))
                .as("the %s the Complete answer reported", algorithm).isEqualTo(answer.checksum());
        assertThat(response.checksumTypeAsString()).as("the checksum type the Complete answer reported")
                .isEqualTo(type);
        assertThat(response.eTag()).as("the ETag the Complete answer reported").isEqualTo(answer.eTag());
        PutMpuVerifiers.assertMultipartUpload(mockServer(), payload);
    }

    static Stream<Arguments> putObject_singlePutOnManagedCrt_returnsTheChecksumOfThePut() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.CrtCreate.class)
                .feature(ChecksumCalculationFeature.class)
                .with(RequestChecksum.all())
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_singlePutOnManagedCrt_returnsTheChecksumOfThePut(ClientConfig config, RequestChecksum requestChecksum)
            throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        Payload payload = payload(ONE_PUT);
        PutObjectResponse response = upload(s3, requestChecksum, payload);

        String algorithm = requestChecksum.expectedAlgorithm(config.value(ChecksumCalculationFeature.class));
        CapturedResponse put = mockServer().exchangeMatching(S3RequestFilters.simplePut()).response();
        List<String> reported = new ArrayList<>();
        for (String candidate : ALGORITHMS) {
            if (put.headers().containsKey("x-amz-checksum-" + candidate.toLowerCase(Locale.ROOT))) {
                reported.add(candidate);
            }
        }
        assertThat(reported).as("the algorithms of the PutObject answer, from the request configuration")
                .containsExactly(algorithm);
        assertThat(put.header("x-amz-checksum-type")).as("the checksum type of the PutObject answer")
                .isEqualTo("FULL_OBJECT");
        assertThat(checksumOf(response, algorithm)).as("the %s the PutObject answer reported", algorithm)
                .isEqualTo(put.header("x-amz-checksum-" + algorithm.toLowerCase(Locale.ROOT)));
        assertThat(response.checksumTypeAsString()).as("the checksum type the PutObject answer reported")
                .isEqualTo("FULL_OBJECT");
        PutMpuVerifiers.assertSimplePut(mockServer(), payload, 1);
    }

    private PutObjectResponse upload(S3AsyncClient s3, RequestChecksum requestChecksum, Payload payload)
            throws Exception {
        PutMpuMockResponders.registerAll(mockServer());
        PutObjectResponse response = FutureWait.await(s3.putObject(requestChecksum.request(bucket(), payload),
                AsyncRequestBody.fromBytes(payload.toByteArray())));
        PutMpuVerifiers.awaitQuiescence(mockServer());
        return response;
    }

    static String checksumOf(PutObjectResponse response, String algorithm) {
        return response.getValueForField("Checksum" + algorithm, String.class).orElse(null);
    }

    private CompletedAnswer completedAnswer() {
        String xml = new String(mockServer().exchangeMatching(S3RequestFilters.completeMultipartUpload())
                .response().body(), StandardCharsets.UTF_8);
        Matcher checksum = XML_CHECKSUM.matcher(xml);
        Matcher type = XML_CHECKSUM_TYPE.matcher(xml);
        Matcher eTag = XML_ETAG.matcher(xml);
        assertThat(checksum.find()).as("the Complete answer reports an object checksum: %s", xml).isTrue();
        assertThat(type.find()).as("the Complete answer reports a checksum type: %s", xml).isTrue();
        assertThat(eTag.find()).as("the Complete answer reports an ETag: %s", xml).isTrue();
        return new CompletedAnswer(checksum.group(1), checksum.group(2), type.group(1),
                eTag.group(1).replace("&quot;", "\""));
    }

    static final class CompletedAnswer {
        private final String algorithm;
        private final String checksum;
        private final String type;
        private final String eTag;

        CompletedAnswer(String algorithm, String checksum, String type, String eTag) {
            this.algorithm = algorithm;
            this.checksum = checksum;
            this.type = type;
            this.eTag = eTag;
        }

        String algorithm() {
            return algorithm;
        }

        String checksum() {
            return checksum;
        }

        String type() {
            return type;
        }

        String eTag() {
            return eTag;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof CompletedAnswer)) {
                return false;
            }
            CompletedAnswer that = (CompletedAnswer) o;
            return algorithm.equals(that.algorithm) && checksum.equals(that.checksum) && type.equals(that.type)
                    && eTag.equals(that.eTag);
        }

        @Override
        public int hashCode() {
            return Objects.hash(algorithm, checksum, type, eTag);
        }

        @Override
        public String toString() {
            return "CompletedAnswer[algorithm=" + algorithm + ", checksum=" + checksum + ", type=" + type
                    + ", eTag=" + eTag + "]";
        }
    }
}
