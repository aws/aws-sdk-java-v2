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

package software.amazon.awssdk.services.s3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static software.amazon.awssdk.testutils.service.S3BucketUtils.temporaryBucketName;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.model.ChecksumAlgorithm;
import software.amazon.awssdk.services.s3.model.ChecksumMode;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.GetPartRequest;
import software.amazon.awssdk.services.s3.model.GetPartResponse;
import software.amazon.awssdk.services.s3.model.MultipartUploadStatus;
import software.amazon.awssdk.services.s3.model.NoSuchPartException;
import software.amazon.awssdk.services.s3.model.NoSuchUploadException;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;

public class GetPartIntegrationTest extends S3IntegrationTestBase {
    private static final String BUCKET = temporaryBucketName(GetPartIntegrationTest.class);
    private static final byte[] FIRST_PART_CONTENT = repeatedBytes(5 * 1024 * 1024, (byte) 'a');
    private static final byte[] SECOND_PART_CONTENT = repeatedBytes(1024, (byte) 'b');
    private static final byte[] RANGE_PART_CONTENT = "0123456789".getBytes(StandardCharsets.UTF_8);

    @BeforeAll
    static void setUpFixture() throws Exception {
        S3IntegrationTestBase.setUp();
        createBucket(BUCKET);
    }

    @AfterAll
    static void tearDownFixture() {
        try {
            deleteBucketAndAllContents(BUCKET);
        } finally {
            S3IntegrationTestBase.cleanUpResources();
        }
    }

    @Test
    void getPart_beforeAndAfterCompletion_returnsExpectedPartsAndMetadata() {
        String key = uniqueKey("get-part-before-and-after-completion");
        CreateMultipartUploadResponse createResponse =
            s3.createMultipartUpload(r -> r.bucket(BUCKET)
                                          .key(key)
                                          .checksumAlgorithm(ChecksumAlgorithm.CRC32));
        String uploadId = createResponse.uploadId();

        try {
            UploadPartResponse firstUpload = uploadPart(key, uploadId, 1, FIRST_PART_CONTENT);
            UploadPartResponse secondUpload = uploadPart(key, uploadId, 2, SECOND_PART_CONTENT);

            assertPart(getPart(key, uploadId, 1),
                       FIRST_PART_CONTENT,
                       firstUpload.eTag(),
                       firstUpload.checksumCRC32(),
                       MultipartUploadStatus.IN_PROGRESS);
            assertPart(getPart(key, uploadId, 2),
                       SECOND_PART_CONTENT,
                       secondUpload.eTag(),
                       secondUpload.checksumCRC32(),
                       MultipartUploadStatus.IN_PROGRESS);

            s3.completeMultipartUpload(r -> r.bucket(BUCKET)
                                             .key(key)
                                             .uploadId(uploadId)
                                             .multipartUpload(CompletedMultipartUpload.builder()
                                                                                      .parts(completedPart(1, firstUpload),
                                                                                             completedPart(2, secondUpload))
                                                                                      .build()));

            assertPart(getPart(key, uploadId, 1),
                       FIRST_PART_CONTENT,
                       firstUpload.eTag(),
                       firstUpload.checksumCRC32(),
                       MultipartUploadStatus.COMPLETED);
            assertPart(getPart(key, uploadId, 2),
                       SECOND_PART_CONTENT,
                       secondUpload.eTag(),
                       secondUpload.checksumCRC32(),
                       MultipartUploadStatus.COMPLETED);
        } finally {
            cleanUpUploadAndObject(key, uploadId);
        }
    }

    @Test
    void getPart_withRange_returnsRequestedBytesAndContentRange() {
        String key = uniqueKey("get-part-range");
        CreateMultipartUploadResponse createResponse =
            s3.createMultipartUpload(r -> r.bucket(BUCKET).key(key));
        String uploadId = createResponse.uploadId();

        try {
            uploadPart(key, uploadId, 1, RANGE_PART_CONTENT);

            ResponseBytes<GetPartResponse> response =
                s3.getPartAsBytes(r -> r.bucket(BUCKET)
                                        .key(key)
                                        .uploadId(uploadId)
                                        .partNumber(1)
                                        .range("bytes=2-5"));

            assertThat(response.asByteArray()).containsExactly(Arrays.copyOfRange(RANGE_PART_CONTENT, 2, 6));
            assertThat(response.response().contentRange()).isEqualTo("bytes 2-5/10");
        } finally {
            abortMultipartUploadIfExists(key, uploadId);
        }
    }

    @Test
    void getPart_withMissingPart_throwsNoSuchPartException() {
        String key = uniqueKey("get-part-missing-part");
        CreateMultipartUploadResponse createResponse =
            s3.createMultipartUpload(r -> r.bucket(BUCKET).key(key));
        String uploadId = createResponse.uploadId();

        try {
            uploadPart(key, uploadId, 1, RANGE_PART_CONTENT);

            GetPartRequest request = GetPartRequest.builder()
                                                   .bucket(BUCKET)
                                                   .key(key)
                                                   .uploadId(uploadId)
                                                   .partNumber(2)
                                                   .build();

            assertThatThrownBy(() -> s3.getPartAsBytes(request))
                .isInstanceOf(NoSuchPartException.class);
        } finally {
            abortMultipartUploadIfExists(key, uploadId);
        }
    }

    private static UploadPartResponse uploadPart(String key, String uploadId, int partNumber, byte[] content) {
        return s3.uploadPart(r -> r.bucket(BUCKET)
                                   .key(key)
                                   .uploadId(uploadId)
                                   .partNumber(partNumber)
                                   .checksumAlgorithm(ChecksumAlgorithm.CRC32),
                             RequestBody.fromBytes(content));
    }

    private static ResponseBytes<GetPartResponse> getPart(String key, String uploadId, int partNumber) {
        return s3.getPartAsBytes(r -> r.bucket(BUCKET)
                                      .key(key)
                                      .uploadId(uploadId)
                                      .partNumber(partNumber)
                                      .checksumMode(ChecksumMode.ENABLED));
    }

    private static CompletedPart completedPart(int partNumber, UploadPartResponse uploadPartResponse) {
        return CompletedPart.builder()
                            .partNumber(partNumber)
                            .eTag(uploadPartResponse.eTag())
                            .checksumCRC32(uploadPartResponse.checksumCRC32())
                            .build();
    }

    private static void assertPart(ResponseBytes<GetPartResponse> response,
                                   byte[] expectedContent,
                                   String expectedETag,
                                   String expectedChecksum,
                                   MultipartUploadStatus expectedStatus) {
        assertThat(response.asByteArray()).containsExactly(expectedContent);
        assertThat(response.response().contentLength()).isEqualTo((long) expectedContent.length);
        assertThat(response.response().eTag()).isEqualTo(expectedETag);
        assertThat(response.response().checksumCRC32()).isEqualTo(expectedChecksum);
        assertThat(response.response().multipartUploadStatus()).isEqualTo(expectedStatus);
    }

    private static void cleanUpUploadAndObject(String key, String uploadId) {
        try {
            abortMultipartUploadIfExists(key, uploadId);
        } finally {
            s3.deleteObject(r -> r.bucket(BUCKET).key(key));
        }
    }

    private static void abortMultipartUploadIfExists(String key, String uploadId) {
        try {
            s3.abortMultipartUpload(r -> r.bucket(BUCKET).key(key).uploadId(uploadId));
        } catch (NoSuchUploadException ignored) {
        }
    }

    private static byte[] repeatedBytes(int length, byte value) {
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, value);
        return bytes;
    }

    private static String uniqueKey(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }
}
