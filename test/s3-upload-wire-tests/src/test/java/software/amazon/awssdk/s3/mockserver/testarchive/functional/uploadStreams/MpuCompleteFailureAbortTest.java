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

import java.util.List;
import java.util.function.Predicate;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.Request;
import software.amazon.awssdk.s3.mockserver.server.RequestMatchers;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuVerifiers;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

public class MpuCompleteFailureAbortTest extends S3TestBase {

    private static final Logger LOG = LogManager.getLogger(MpuCompleteFailureAbortTest.class);

    private static final String KEY = "upload-streams/mpu-complete-failure";

    private static final int SIZE = 8 * 1024 * 1024 + 1024;

    private static final int HANDSHAKE_REQUESTS = 4;

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#crtCreate")
    public void putObject_completeRejectedOnCrtMpu_abortsOnce(ClientConfig config) {
        S3AsyncClient s3 = asyncClient(config);
        int aborts = uploadAndCountAborts(s3, false);
        assertThat(aborts).as("the managed CRT client aborts once — the duplicate is specific to the shared "
                        + "managed-multipart path").isEqualTo(1);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#nettyNioAndAwsCrtAsyncWithMultipartOn")
    public void putObject_completeRejectedOnManagedMpu_surfacesBadDigestAndAborts(ClientConfig config) {
        S3AsyncClient s3 = asyncClient(config);
        int aborts = uploadAndCountAborts(s3, false);
        assertThat(aborts)
                .as("AbortMultipartUpload count: at least one; the managed multipart path may send it more than once"
                        + " on this path, and this row asserts only that the upload is aborted")
                .isGreaterThanOrEqualTo(1);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#nettyNioAndAwsCrtAsyncWithMultipartOn")
    public void putObject_errorIn200CompleteOnManagedMpu_surfacesBadDigestAndAborts(ClientConfig config) {
        S3AsyncClient s3 = asyncClient(config);
        int aborts = uploadAndCountAborts(s3, true);
        assertThat(aborts)
                .as("AbortMultipartUpload count: at least one; the managed multipart path may send it more than once"
                        + " on this path, and this row asserts only that the upload is aborted")
                .isGreaterThanOrEqualTo(1);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#crtCreate")
    public void putObject_errorIn200CompleteOnCrtMpu_surfacesBadDigestAndAbortsOnce(ClientConfig config) {
        S3AsyncClient s3 = asyncClient(config);
        int aborts = uploadAndCountAborts(s3, true);
        assertThat(aborts).as("the same one abort as for the 400 answer").isEqualTo(1);
    }

    private int uploadAndCountAborts(S3AsyncClient s3, boolean in200) {
        Payload payload = Payload.ofSize(SIZE);

        Predicate<Request> complete = RequestMatchers.method("POST")
                .and(RequestMatchers.pathContains("uploadId"))
                .and(request -> !request.path().contains("partNumber"));
        if (in200) {
            PutMpuMockResponders.registerBadDigestIn200On(mockServer(), complete);
        } else {
            PutMpuMockResponders.registerBadDigestOn(mockServer(), complete);
        }
        PutMpuMockResponders.registerMultipartUpload(mockServer());

        PutObjectRequest request = PutObjectRequest.builder().bucket(bucket()).key(KEY).build();
        expectS3Error("BadDigest", () -> FutureWait.await(s3.putObject(request,
                AsyncRequestBody.fromBytes(payload.toByteArray()))));

        PutMpuVerifiers.awaitQuiescence(mockServer());
        assertThat(mockServer().exchangeMatching(S3RequestFilters.completeMultipartUpload())
                .response().statusCode()).as("the status the completion was answered with").isEqualTo(in200 ? 200 : 400);

        List<CapturedRequest> aborts =
                mockServer().requestsMatching(S3RequestFilters.abortMultipartUpload());
        long uploadIds = aborts.stream()
                .map(abort -> abort.queryParameter("uploadId"))
                .distinct()
                .count();
        assertThat(aborts.isEmpty() || uploadIds == 1).as(() -> "every abort should target the one upload, saw " + aborts.size()
                        + " abort(s) across " + uploadIds + " uploadId(s)").isTrue();

        LOG.info("failed MPU: {} handshake request(s) + {} abort(s)",
                mockServer().requestCount() - aborts.size(), aborts.size());

        int abortCount = aborts.size();
        assertSettledRequestCount(HANDSHAKE_REQUESTS + abortCount);
        return abortCount;
    }
}
