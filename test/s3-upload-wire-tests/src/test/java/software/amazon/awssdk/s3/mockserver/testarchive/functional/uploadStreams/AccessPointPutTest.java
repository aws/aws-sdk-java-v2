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
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.StoredObject;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuVerifiers;
import software.amazon.awssdk.s3.mockserver.testarchive.ResolvedTarget;
import software.amazon.awssdk.s3.mockserver.testarchive.S3Target;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.AccessPointRequests;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.Payloads;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.Targets;
import software.amazon.awssdk.services.s3.S3Client;

public class AccessPointPutTest extends S3TestBase {

    private static final String KEY = "upload-streams/access-point";

    private static final int SMALL = 1024;

    private static final int BELOW = 1024 * 1024;

    private static final int ABOVE = 9 * 1024 * 1024;

    private static final int PART_SIZE = 8 * 1024 * 1024;

    static Stream<Arguments> putObject_smallBodyThenGetThroughAccessPoint_bothAddressTheTarget() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.Apache.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(Targets.of(S3Target.AP_ARN, S3Target.AP_ALIAS))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_smallBodyThenGetThroughAccessPoint_bothAddressTheTarget(ClientConfig config, S3Target target) {
        S3Client s3 = syncClient(config);
        ResolvedTarget resolved = target(target);
        StoredObject object = StoredObject.singlePutCrc32(SMALL);
        accessPoints().registerRefusals(mockServer());
        GetMockResponders.register(mockServer(), KEY, object);
        PutMpuMockResponders.registerAll(mockServer(), false, accessPoints());

        s3.putObject(b -> b.bucket(resolved.bucket()).key(KEY),
                RequestBody.fromBytes(object.payload().toByteArray()));
        byte[] read = s3.getObjectAsBytes(b -> b.bucket(resolved.bucket()).key(KEY)).asByteArray();

        assertThat(read).as("the read returns the stored object").isEqualTo(object.payload().toByteArray());
        AccessPointRequests.assertEveryRequestAddressed(mockServer(), resolved, region(), KEY);
        assertTotalRequests(2);
    }

    static Stream<Arguments> putObject_belowAndAboveThresholdThroughAccessPoint_splitsOnlyAboveThresholdOnTheTarget() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.NettyNio.class, HttpClientFeature.CrtCreate.class)
                .feature(MultipartFeature.class, MultipartFeature.EnabledDefault.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(Targets.of(S3Target.AP_ARN, S3Target.AP_ALIAS))
                .with(Payloads.sizes(BELOW, ABOVE))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_belowAndAboveThresholdThroughAccessPoint_splitsOnlyAboveThresholdOnTheTarget(
            ClientConfig config, S3Target target, int payloadSize) throws Exception {
        ConfiguredClient c = client(config);
        ResolvedTarget resolved = target(target);
        Payload payload = payload(payloadSize);
        PutMpuMockResponders.registerAll(mockServer(), false, accessPoints());

        FutureWait.await(c.asyncClient().putObject(b -> b.bucket(resolved.bucket()).key(KEY),
                AsyncRequestBody.fromBytes(payload.toByteArray())));

        PutMpuVerifiers.awaitQuiescence(mockServer());
        AccessPointRequests.assertEveryRequestAddressed(mockServer(), resolved, region(), KEY);
        if (payloadSize > PART_SIZE) {
            AccessPointRequests.assertMultipartAnswersNameTheFrontedBucket(mockServer(), resolved, region(), KEY);
            PutMpuVerifiers.assertPartsAtSize(payload, PutMpuVerifiers.latestAttemptPerPart(mockServer()), PART_SIZE);
            PutMpuVerifiers.assertMultipartUpload(mockServer(), payload);
        } else {
            PutMpuVerifiers.assertSimplePut(mockServer(), payload, 1);
        }
    }
}
