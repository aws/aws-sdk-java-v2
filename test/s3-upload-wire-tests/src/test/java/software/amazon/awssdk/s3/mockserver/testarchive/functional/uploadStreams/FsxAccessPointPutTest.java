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
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.fsx.FsxForbiddenHeaderList.Operation;
import software.amazon.awssdk.s3.mockserver.server.helpers.fsx.FsxMockServer;
import software.amazon.awssdk.s3.mockserver.server.helpers.fsx.FsxProfile;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuVerifiers;
import software.amazon.awssdk.s3.mockserver.testarchive.Dimension;
import software.amazon.awssdk.s3.mockserver.testarchive.ResolvedTarget;
import software.amazon.awssdk.s3.mockserver.testarchive.S3Target;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.AccessPointRequests;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FsxAccessPoints;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.Payloads;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.Targets;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;

public class FsxAccessPointPutTest extends S3TestBase {

    private static final String KEY = "upload-streams/fsx-access-point";

    private static final int SMALL = 1024;

    private static final int BELOW = 1024 * 1024;

    private static final int ABOVE = 9 * 1024 * 1024;

    private static final int PART_SIZE = 8 * 1024 * 1024;

    private static final int HANDSHAKE_REQUESTS = 4;

    static Stream<Arguments> putObject_belowAndAboveThresholdThroughFsxAccessPointOnJavaMultipart_returnsTheFileSystemsAnswer() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.NettyNio.class, HttpClientFeature.AwsCrtAsync.class)
                .feature(MultipartFeature.class, MultipartFeature.EnabledDefault.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(Targets.of(S3Target.FSX_ONTAP_ARN, S3Target.FSX_ONTAP_ALIAS, S3Target.FSX_OPENZFS_ARN,
                        S3Target.FSX_OPENZFS_ALIAS))
                .with(Payloads.sizes(BELOW, ABOVE))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_belowAndAboveThresholdThroughFsxAccessPointOnJavaMultipart_returnsTheFileSystemsAnswer(
            ClientConfig config, S3Target target, int payloadSize) throws Exception {
        ConfiguredClient c = client(config);
        uploadAndAssertTheFileSystemsAnswer(c, target, payloadSize, true);
    }

    static Stream<Arguments> putObject_belowAndAboveThresholdThroughFsxAccessPointOnPlainClients_sendsOnePutObject() {
        return Stream.concat(
                Sweep.clients()
                        .group(HttpClientFeature.class, HttpClientFeature.AllSync.class)
                        .feature(RetryFeature.class, RetryFeature.None.class)
                        .with(fsxTargets())
                        .with(Payloads.sizes(BELOW, ABOVE))
                        .arguments(),
                Sweep.clients()
                        .feature(HttpClientFeature.class, HttpClientFeature.NettyNio.class,
                                HttpClientFeature.AwsCrtAsync.class)
                        .feature(MultipartFeature.class, MultipartFeature.Disabled.class)
                        .feature(RetryFeature.class, RetryFeature.None.class)
                        .with(fsxTargets())
                        .with(Payloads.sizes(BELOW, ABOVE))
                        .arguments());
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_belowAndAboveThresholdThroughFsxAccessPointOnPlainClients_sendsOnePutObject(
            ClientConfig config, S3Target target, int payloadSize) throws Exception {
        ConfiguredClient c = client(config);
        ResolvedTarget resolved = target(target);
        Payload payload = payload(payloadSize);
        FsxMockServer fsx = FsxAccessPoints.through(mockServer(), resolved, FsxProfile.Deployment.US_EAST_1);
        PutMpuMockResponders.registerAll(fsx, false, accessPoints(target.kind()));

        PutObjectResponse response = c.asyncClient() != null
                ? FutureWait.await(c.asyncClient().putObject(b -> b.bucket(resolved.bucket()).key(KEY),
                        AsyncRequestBody.fromBytes(payload.toByteArray())))
                : c.client().putObject(b -> b.bucket(resolved.bucket()).key(KEY),
                        RequestBody.fromBytes(payload.toByteArray()));

        if (fsx.profile().keepsPartsAndChecksums()) {
            assertThat(response.eTag()).as("OpenZFS's ETag of a PutObject").matches("\"[0-9a-f]{32}\"");
        } else {
            assertThat(response.eTag()).as("ONTAP's ETag").endsWith("-1\"");
        }
        assertThat(response.serverSideEncryptionAsString()).as("the encryption the file system reported")
                .isEqualTo(FsxProfile.SSE_FSX);
        PutMpuVerifiers.awaitQuiescence(mockServer());
        AccessPointRequests.assertEveryRequestAddressed(mockServer(), resolved, region(), KEY);
        FsxAccessPoints.assertSdkSentNoForbiddenHeader(mockServer(), resolved, FsxProfile.Deployment.US_EAST_1);
        PutMpuVerifiers.assertSimplePut(mockServer(), payload, 1);
    }

    static Stream<Arguments> putObject_belowAndAboveThresholdThroughFsxAccessPointOnManagedCrt_returnsTheFileSystemsAnswer() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.CrtCreate.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(Targets.of(S3Target.FSX_ONTAP_ARN, S3Target.FSX_ONTAP_ALIAS, S3Target.FSX_OPENZFS_ARN,
                        S3Target.FSX_OPENZFS_ALIAS))
                .with(Payloads.sizes(BELOW, ABOVE))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_belowAndAboveThresholdThroughFsxAccessPointOnManagedCrt_returnsTheFileSystemsAnswer(
            ClientConfig config, S3Target target, int payloadSize) throws Exception {
        ConfiguredClient c = client(config);
        uploadAndAssertTheFileSystemsAnswer(c, target, payloadSize, payloadSize <= PART_SIZE);
    }

    private void uploadAndAssertTheFileSystemsAnswer(ConfiguredClient c, S3Target target, int payloadSize,
                                                     boolean checkChecksum) throws Exception {
        ResolvedTarget resolved = target(target);
        Payload payload = payload(payloadSize);
        FsxMockServer fsx = FsxAccessPoints.through(mockServer(), resolved, FsxProfile.Deployment.US_EAST_1);
        PutMpuMockResponders.registerAll(fsx, false, accessPoints(target.kind()));

        PutObjectResponse response = FutureWait.await(c.asyncClient().putObject(
                b -> b.bucket(resolved.bucket()).key(KEY), AsyncRequestBody.fromBytes(payload.toByteArray())));

        boolean multipart = payloadSize > PART_SIZE;
        boolean keepsParts = fsx.profile().keepsPartsAndChecksums();
        if (!keepsParts) {
            assertThat(response.eTag()).as("ONTAP's ETag").endsWith("-1\"");
        } else if (multipart) {
            assertThat(response.eTag()).as("OpenZFS's ETag of a two-part upload").endsWith("-2\"");
        } else {
            assertThat(response.eTag()).as("OpenZFS's ETag of a PutObject").matches("\"[0-9a-f]{32}\"");
        }
        assertThat(response.serverSideEncryptionAsString()).as("the encryption the file system reported")
                .isEqualTo(FsxProfile.SSE_FSX);
        if (!keepsParts) {
            assertThat(response.checksumCRC32()).as("ONTAP reports no checksum").isNull();
        } else if (checkChecksum) {
            assertThat(response.checksumCRC32()).as("the CRC32 OpenZFS reported").isNotNull();
        }
        PutMpuVerifiers.awaitQuiescence(mockServer());
        AccessPointRequests.assertEveryRequestAddressed(mockServer(), resolved, region(), KEY);
        FsxAccessPoints.assertSdkSentNoForbiddenHeader(mockServer(), resolved, FsxProfile.Deployment.US_EAST_1);
        if (multipart) {
            FsxAccessPoints.assertMultipartAnswersNameTheAlias(mockServer(), resolved, KEY);
            PutMpuVerifiers.assertPartsAtSize(payload, PutMpuVerifiers.latestAttemptPerPart(mockServer()), PART_SIZE);
            PutMpuVerifiers.assertMultipartUpload(mockServer(), payload);
        } else {
            PutMpuVerifiers.assertSimplePut(mockServer(), payload, 1);
        }
    }

    static Stream<Arguments> putObject_aboveThresholdToOpenZfsInUsWest2OnManagedCrt_failsAtCompleteAndAbortsOnce() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.CrtCreate.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(Targets.of(S3Target.FSX_OPENZFS_ARN, S3Target.FSX_OPENZFS_ALIAS))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_aboveThresholdToOpenZfsInUsWest2OnManagedCrt_failsAtCompleteAndAbortsOnce(
            ClientConfig config, S3Target target) {
        ConfiguredClient c = client(config);
        assertThat(uploadToOpenZfsInUsWest2AndCountAborts(c, target)).as("aborts of the one upload").isEqualTo(1);
    }

    private int uploadToOpenZfsInUsWest2AndCountAborts(ConfiguredClient c, S3Target target) {
        ResolvedTarget resolved = target(target);
        Payload payload = payload(ABOVE);
        FsxMockServer fsx = FsxAccessPoints.through(mockServer(), resolved, FsxProfile.Deployment.US_WEST_2);
        PutMpuMockResponders.registerAll(fsx, false, accessPoints(target.kind()));

        expectS3Error("NotImplemented", () -> FutureWait.await(c.asyncClient().putObject(
                b -> b.bucket(resolved.bucket()).key(KEY), AsyncRequestBody.fromBytes(payload.toByteArray()))));

        PutMpuVerifiers.awaitQuiescence(mockServer());
        AccessPointRequests.assertEveryRequestAddressed(mockServer(), resolved, region(), KEY);
        assertThat(FsxAccessPoints.forbiddenHeadersTheSdkSent(mockServer(), resolved, FsxProfile.Deployment.US_WEST_2))
                .as("the headers the SDK added that OpenZFS refuses in us-west-2")
                .containsExactly(Operation.COMPLETE_MULTIPART_UPLOAD + " x-amz-mp-object-size");
        CapturedExchange complete = mockServer().exchangeMatching(S3RequestFilters.completeMultipartUpload());
        assertThat(complete.request().header("x-amz-mp-object-size")).as("the object size the Complete declared")
                .isEqualTo(String.valueOf(ABOVE));
        assertThat(complete.response().statusCode()).as("the status the Complete was answered with").isEqualTo(501);
        PutMpuVerifiers.assertPartsAtSize(payload, PutMpuVerifiers.latestAttemptPerPart(mockServer()), PART_SIZE);
        List<CapturedRequest> aborts = mockServer().requestsMatching(S3RequestFilters.abortMultipartUpload());
        String uploadId = complete.request().queryParameter("uploadId");
        assertThat(uploadId).as("the Complete names an upload").isNotEmpty();
        assertThat(aborts).as(() -> "every abort names the upload the Complete was refused for: " + aborts)
                .allSatisfy(abort -> assertThat(abort.queryParameter("uploadId")).isEqualTo(uploadId));
        int abortCount = aborts.size();
        assertSettledRequestCount(HANDSHAKE_REQUESTS + abortCount);
        return abortCount;
    }

    static Stream<Arguments> putObject_ifNoneMatchThroughFsxAccessPoint_isRefusedWithNotImplementedOnce() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.NettyNio.class)
                .feature(MultipartFeature.class, MultipartFeature.EnabledDefault.class)
                .feature(RetryFeature.class, RetryFeature.Default.class)
                .with(Targets.of(S3Target.FSX_ONTAP_ARN, S3Target.FSX_ONTAP_ALIAS, S3Target.FSX_OPENZFS_ARN,
                        S3Target.FSX_OPENZFS_ALIAS))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_ifNoneMatchThroughFsxAccessPoint_isRefusedWithNotImplementedOnce(ClientConfig config,
                                                                                    S3Target target) {
        ConfiguredClient c = client(config);
        ResolvedTarget resolved = target(target);
        Payload payload = payload(SMALL);
        FsxMockServer fsx = FsxAccessPoints.through(mockServer(), resolved, FsxProfile.Deployment.US_EAST_1);
        PutMpuMockResponders.registerAll(fsx, false, accessPoints(target.kind()));

        expectS3Error("NotImplemented", () -> FutureWait.await(c.asyncClient().putObject(
                b -> b.bucket(resolved.bucket()).key(KEY).ifNoneMatch("*"),
                AsyncRequestBody.fromBytes(payload.toByteArray()))));

        AccessPointRequests.assertEveryRequestAddressed(mockServer(), resolved, region(), KEY);
        FsxAccessPoints.assertSdkSentNoForbiddenHeader(mockServer(), resolved, FsxProfile.Deployment.US_EAST_1,
                "If-None-Match");
        CapturedExchange put = mockServer().exchangeMatching(S3RequestFilters.simplePut());
        assertThat(put.request().header("If-None-Match")).as("the condition the PutObject carried").isEqualTo("*");
        assertThat(put.response().statusCode()).as("the status the PutObject was answered with").isEqualTo(501);
        assertTotalRequests(1);
    }

    private static Dimension<S3Target> fsxTargets() {
        return Targets.of(S3Target.FSX_ONTAP_ARN, S3Target.FSX_ONTAP_ALIAS, S3Target.FSX_OPENZFS_ARN,
                S3Target.FSX_OPENZFS_ALIAS);
    }
}
