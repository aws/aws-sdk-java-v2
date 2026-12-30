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
import static org.assertj.core.api.Assumptions.assumeThat;

import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.profiles.ProfileFile;
import software.amazon.awssdk.profiles.ProfileFileSystemSetting;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.BooleanFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.UseArnRegionFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;
import software.amazon.awssdk.s3.mockserver.server.helpers.AccessPoint;
import software.amazon.awssdk.s3.mockserver.server.helpers.AccessPointRegistry;
import software.amazon.awssdk.s3.mockserver.server.helpers.S3Host;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuVerifiers;
import software.amazon.awssdk.s3.mockserver.testarchive.ResolvedTarget;
import software.amazon.awssdk.s3.mockserver.testarchive.S3Target;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.AccessPointRequests;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.services.s3.S3SystemSetting;
import software.amazon.awssdk.utils.StringUtils;

public class AccessPointArnRegionTest extends S3TestBase {

    private static final String KEY = "upload-streams/access-point-arn-region";

    private static final int ABOVE = 9 * 1024 * 1024;

    private static final int PART_SIZE = 8 * 1024 * 1024;

    static Stream<Arguments> putObject_crossRegionArnOnJavaClients_isRefusedUnlessUseArnRegionIsTrue() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.Apache.class, HttpClientFeature.NettyNio.class)
                .feature(MultipartFeature.class, MultipartFeature.EnabledDefault.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .feature(UseArnRegionFeature.class, BooleanFeature.Unset.class, BooleanFeature.True.class)
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_crossRegionArnOnJavaClients_isRefusedUnlessUseArnRegionIsTrue(ClientConfig config) throws Exception {
        ConfiguredClient c = client(config);
        ResolvedTarget crossRegion = crossRegionTarget();
        Payload payload = payload(ABOVE);
        PutMpuMockResponders.registerAll(mockServer(), false, registry(crossRegion));
        boolean async = c.value(MultipartFeature.class) != null;

        if (c.value(UseArnRegionFeature.class) == BooleanFeature.State.UNSET) {
            assumeNoUseArnRegionFromTheEnvironment();
            SdkClientException refused = expectThrows(SdkClientException.class, () -> put(c, async, crossRegion,
                    payload));
            assertRefusedNamingBothRegions(refused, crossRegion);
            assertTotalRequests(0);
            return;
        }
        put(c, async, crossRegion, payload);
        PutMpuVerifiers.awaitQuiescence(mockServer());
        AccessPointRequests.assertEveryRequestAddressed(mockServer(), crossRegion, region(), KEY);
        if (async) {
            AccessPointRequests.assertMultipartAnswersNameTheFrontedBucket(mockServer(), crossRegion, region(), KEY);
            PutMpuVerifiers.assertPartsAtSize(payload, PutMpuVerifiers.latestAttemptPerPart(mockServer()), PART_SIZE);
            PutMpuVerifiers.assertMultipartUpload(mockServer(), payload);
        } else {
            PutMpuVerifiers.assertSimplePut(mockServer(), payload, 1);
        }
    }

    private void put(ConfiguredClient c, boolean async, ResolvedTarget target, Payload payload) throws Exception {
        if (async) {
            try {
                FutureWait.await(c.asyncClient().putObject(b -> b.bucket(target.bucket()).key(KEY),
                        AsyncRequestBody.fromBytes(payload.toByteArray())));
            } catch (ExecutionException e) {
                if (e.getCause() instanceof RuntimeException) {
                    throw (RuntimeException) e.getCause();
                }
                throw e;
            }
        } else {
            c.client().putObject(b -> b.bucket(target.bucket()).key(KEY), RequestBody.fromBytes(payload.toByteArray()));
        }
    }

    private Region otherRegion() {
        return Region.US_EAST_1.equals(region()) ? Region.US_WEST_2 : Region.US_EAST_1;
    }

    private ResolvedTarget crossRegionTarget() {
        AccessPoint home = target(S3Target.AP_ARN).accessPoint();
        String regionSuffix = "-" + region().id() + "-an";
        if (!home.bucket().endsWith(regionSuffix)) {
            throw new IllegalStateException("not an account-regional bucket name in " + region() + ": " + home.bucket());
        }
        String otherBucket = home.bucket().substring(0, home.bucket().length() - regionSuffix.length())
                + "-" + otherRegion().id() + "-an";
        AccessPoint other = AccessPoint.of(home.name(), home.accountId(), otherRegion().id(),
                home.name() + "-" + StringUtils.repeat("1", 34) + S3Host.ALIAS_SUFFIX, otherBucket);
        return ResolvedTarget.of(S3Target.AP_ARN, other);
    }

    private AccessPointRegistry registry(ResolvedTarget crossRegion) {
        AccessPoint[] all = new AccessPoint[accessPoints().accessPoints().size() + 1];
        accessPoints().accessPoints().toArray(all);
        all[all.length - 1] = crossRegion.accessPoint();
        return AccessPointRegistry.of(all);
    }

    private static void assumeNoUseArnRegionFromTheEnvironment() {
        assumeThat(S3SystemSetting.AWS_S3_USE_ARN_REGION.getStringValue())
                .as("the aws.s3UseArnRegion system property or the AWS_S3_USE_ARN_REGION environment variable")
                .isEmpty();
        String profile = ProfileFileSystemSetting.AWS_PROFILE.getStringValueOrThrow();
        Optional<String> fromProfile = ProfileFile.defaultProfileFile().profile(profile)
                .flatMap(p -> p.property("s3_use_arn_region"));
        assumeThat(fromProfile).as("s3_use_arn_region in profile %s", profile).isEmpty();
    }

    private void assertRefusedNamingBothRegions(SdkClientException refused, ResolvedTarget crossRegion) {
        String expected = "region from ARN `" + crossRegion.accessPoint().region() + "` does not match client region `"
                + region().id() + "` and UseArnRegion is `false`";
        assertThat(String.valueOf(refused.getMessage()))
                .as(() -> "the refusal names both regions (" + expected + "): " + refused)
                .contains(expected);
    }
}
