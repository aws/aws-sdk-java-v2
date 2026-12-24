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
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.BooleanFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.ClientRegionFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.CrossRegionAccessFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.BucketRegion;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuVerifiers;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.CrossRegionRequests;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.MockBucket;

public class CrossRegionBucketPutTest extends S3TestBase {

    private static final String KEY = "upload-streams/cross-region-bucket";

    private static final int SMALL = 1024;

    private static final int ABOVE = 9 * 1024 * 1024;

    private static final int PART_SIZE = 8 * 1024 * 1024;

    static Stream<Arguments> putObject_bucketInAnotherRegion_followsBucketOnlyWithCrossRegionAccess() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.Apache.class, HttpClientFeature.Apache5.class,
                        HttpClientFeature.UrlConnection.class, HttpClientFeature.AwsCrt.class,
                        HttpClientFeature.NettyNio.class, HttpClientFeature.AwsCrtAsync.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .feature(CrossRegionAccessFeature.class)
                .feature(ClientRegionFeature.class, ClientRegionFeature.EuWest1.class, ClientRegionFeature.UsEast1.class)
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_bucketInAnotherRegion_followsBucketOnlyWithCrossRegionAccess(ClientConfig config) {
        ConfiguredClient c = client(config);
        Region clientRegion = config.value(ClientRegionFeature.class);
        BooleanFeature.State crossRegion = config.value(CrossRegionAccessFeature.class);
        Payload payload = payload(SMALL);
        BucketRegion.of(bucket(), MockBucket.REGION.id()).register(mockServer());
        PutMpuMockResponders.registerAll(mockServer());

        Throwable thrown = null;
        try {
            c.client().putObject(b -> b.bucket(bucket()).key(KEY), RequestBody.fromBytes(payload.toByteArray()));
        } catch (RuntimeException e) {
            thrown = e;
        }

        if (crossRegion == BooleanFeature.State.TRUE) {
            assertThat(thrown).as("the upload succeeds through the bucket's region").isNull();
            int requests = CrossRegionRequests.assertRefusedOnceThenSentToBucketRegion(mockServer(), bucket(),
                    clientRegion, MockBucket.REGION, crossRegion);
            CapturedRequest stored = mockServer().requests().get(requests - 1);
            assertThat(stored.fullBodyLength()).as("the PUT the bucket's region stores carries the payload")
                    .isEqualTo(SMALL);
            assertThat(stored.fullBodyDigest()).as("the PUT the bucket's region stores carries the payload")
                    .isEqualTo(payload.sha256());
            assertTotalRequests(2);
        } else {
            CrossRegionRequests.assertRefusal(thrown, clientRegion, crossRegion);
            CrossRegionRequests.assertRefusedOnce(mockServer(), bucket(), clientRegion, crossRegion);
            assertTotalRequests(1);
        }
    }

    static Stream<Arguments> putObject_bucketInAnotherRegionOnManagedMpu_sendsPartsToBucketRegion() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.NettyNio.class, HttpClientFeature.CrtCreate.class)
                .feature(MultipartFeature.class, MultipartFeature.EnabledDefault.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .feature(CrossRegionAccessFeature.class)
                .feature(ClientRegionFeature.class, ClientRegionFeature.EuWest1.class, ClientRegionFeature.UsEast1.class)
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_bucketInAnotherRegionOnManagedMpu_sendsPartsToBucketRegion(ClientConfig config) {
        ConfiguredClient c = client(config);
        Region clientRegion = config.value(ClientRegionFeature.class);
        BooleanFeature.State crossRegion = config.value(CrossRegionAccessFeature.class);
        Payload payload = payload(ABOVE);
        BucketRegion.of(bucket(), MockBucket.REGION.id()).register(mockServer());
        PutMpuMockResponders.registerAll(mockServer());

        Throwable thrown = null;
        try {
            FutureWait.await(c.asyncClient().putObject(b -> b.bucket(bucket()).key(KEY),
                    AsyncRequestBody.fromBytes(payload.toByteArray())));
        } catch (Exception e) {
            thrown = e;
        }

        if (crossRegion == BooleanFeature.State.TRUE) {
            assertThat(thrown).as("the upload succeeds through the bucket's region").isNull();
            int requests = CrossRegionRequests.assertRefusedOnceThenSentToBucketRegion(mockServer(), bucket(),
                    clientRegion, MockBucket.REGION, crossRegion);
            assertThat(mockServer().requests().get(0)).as("the refused request is the Create")
                    .matches(S3RequestFilters.createMultipartUpload());
            List<CapturedRequest> parts = PutMpuVerifiers.latestAttemptPerPart(mockServer());
            PutMpuVerifiers.assertPartsAtSize(payload, parts, PART_SIZE);
            assertThat(mockServer().requestsMatching(S3RequestFilters.completeMultipartUpload()))
                    .as("one Complete").hasSize(1);
            assertThat(requests).as("Create twice, each part once, one Complete").isEqualTo(3 + parts.size());
            assertSettledRequestCount(requests);
        } else {
            CrossRegionRequests.assertRefusal(thrown, clientRegion, crossRegion);
            CrossRegionRequests.assertRefusedOnce(mockServer(), bucket(), clientRegion, crossRegion);
            assertSettledRequestCount(1);
        }
    }
}
