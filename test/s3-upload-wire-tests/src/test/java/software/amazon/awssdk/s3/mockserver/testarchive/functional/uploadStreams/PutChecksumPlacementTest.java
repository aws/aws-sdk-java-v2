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

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.RequestMatchers;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.S3ServiceHeader;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuVerifiers;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

public class PutChecksumPlacementTest extends S3TestBase {

    private static final String KEY = "upload-streams/put-checksum-placement";

    private static final int SIZE = 8 * 1024 * 1024 + 1024;

    private static final Payload PAYLOAD = Payload.ofSize(SIZE);

    private static final int MPU_REQUESTS = 4;

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#allNonCrt")
    public void putObject_singlePutWithCallerChecksum_carriesChecksumOnPut(ClientConfig config) {
        S3Client s3 = syncClient(config);
        PutMpuMockResponders.registerAll(mockServer());

        s3.putObject(PutObjectRequest.builder()
                        .bucket(bucket()).key(KEY)
                        .checksumCRC32(PAYLOAD.crc32Base64())
                        .build(),
                RequestBody.fromBytes(PAYLOAD.toByteArray()));

        assertThat(mockServer().exchangeMatching(S3RequestFilters.put())
                .request().header("x-amz-checksum-crc32")).isEqualTo(PAYLOAD.crc32Base64());
        assertTotalRequests(1);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#nettyNioAndAwsCrtAsyncWithMultipartOn")
    public void putObject_callerChecksumOnManagedMpu_movesChecksumToCompleteMpu(ClientConfig config) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        assertChecksumRidesCompleteMpu(s3);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#crtCreate")
    public void putObject_callerChecksumOnCrtClient_convertsToMpuWithChecksumOnComplete(ClientConfig config) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        assertChecksumRidesCompleteMpu(s3);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#nettyNioAndAwsCrtAsyncWithMultipartOn")
    public void putObject_sha1RejectedOnCreateWithManagedMpu_endsUpload(ClientConfig config) {
        S3AsyncClient s3 = asyncClient(config);
        assertSha1CreateRejectionEndsTheUpload(s3);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#crtCreate")
    public void putObject_sha1RejectedOnCreateWithCrtMpu_endsUpload(ClientConfig config) {
        S3AsyncClient s3 = asyncClient(config);
        assertSha1CreateRejectionEndsTheUpload(s3);
    }

    private static String sha1Base64(byte[] data) {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 not available", e);
        }
    }

    private void assertSha1CreateRejectionEndsTheUpload(S3AsyncClient s3) {
        mockServer().enqueueResponder(RequestMatchers.method("POST").and(RequestMatchers.pathContains("uploads")),
                (request, body) -> S3ServiceHeader.apply(Response.builder())
                        .status(400)
                        .header("Content-Type", "application/xml")
                        .body("<Error><Code>InvalidRequest</Code>"
                                + "<Message>MOCK stand-in for S3's refusal of a whole-object SHA-1</Message>"
                                + "<RequestId>MOCKSERVERMOCKREQID0</RequestId>"
                                + "<HostId>aGVpbWRhbGwtbW9jay1pZC0yLXBsYWNlaG9sZGVy</HostId></Error>")
                        .build());
        PutMpuMockResponders.registerMultipartUpload(mockServer());

        expectS3Error("InvalidRequest", () -> FutureWait.await(s3.putObject(PutObjectRequest.builder()
                        .bucket(bucket()).key(KEY)
                        .checksumSHA1(sha1Base64(PAYLOAD.toByteArray()))
                        .build(),
                AsyncRequestBody.fromBytes(PAYLOAD.toByteArray()))));

        CapturedRequest create = mockServer().exchangeMatching(S3RequestFilters.createMultipartUpload()).request();
        assertThat(create.header("x-amz-checksum-algorithm")).isEqualTo("SHA1");
        assertThat(create.header("x-amz-checksum-type")).isEqualTo(isManagedCrt(s3) ? "full_object" : "FULL_OBJECT");
        assertThat(create.headers()).as("the caller's value is not on the create, the one request the SDK sends")
                .doesNotContainKey("x-amz-checksum-sha1");

        assertSettledRequestCount(1);
    }

    private void assertChecksumRidesCompleteMpu(S3AsyncClient s3) throws Exception {
        PutMpuMockResponders.registerMultipartUpload(mockServer());

        FutureWait.await(s3.putObject(PutObjectRequest.builder()
                        .bucket(bucket()).key(KEY)
                        .checksumCRC32(PAYLOAD.crc32Base64())
                        .build(),
                AsyncRequestBody.fromBytes(PAYLOAD.toByteArray())));

        PutMpuVerifiers.awaitQuiescence(mockServer());

        CapturedRequest complete = mockServer().exchangeMatching(S3RequestFilters.completeMultipartUpload()).request();
        assertThat(complete.header("x-amz-checksum-crc32"))
                .as("the caller's whole-object checksum is carried on CompleteMultipartUpload").isEqualTo(PAYLOAD.crc32Base64());

        String type = isManagedCrt(s3) ? "full_object" : "FULL_OBJECT";
        CapturedRequest create = mockServer().exchangeMatching(S3RequestFilters.createMultipartUpload()).request();
        assertThat(create.header("x-amz-checksum-algorithm")).isEqualTo("CRC32");
        assertThat(create.header("x-amz-checksum-type")).isEqualTo(type);
        assertThat(complete.header("x-amz-checksum-type")).isEqualTo(type);
        assertThat(complete.header("x-amz-mp-object-size")).isEqualTo(String.valueOf(PAYLOAD.toByteArray().length));

        mockServer().requestsMatching(S3RequestFilters.uploadPart()).forEach(part -> {
            assertThat(part.header("x-amz-trailer")).as("each part declares its own CRC32 trailer")
                    .isEqualTo("x-amz-checksum-crc32");
            assertThat(part.headers()).as("the part's own value is streamed as a trailer, not declared in the head")
                    .doesNotContainKey("x-amz-checksum-crc32");
        });

        assertSettledRequestCount(MPU_REQUESTS);
    }
}
