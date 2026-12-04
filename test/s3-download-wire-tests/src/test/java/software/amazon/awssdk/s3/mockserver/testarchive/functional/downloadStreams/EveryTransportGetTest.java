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

import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.AllNonCrt;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.StoredObject;
import software.amazon.awssdk.s3.mockserver.testarchive.ChecksumModeOption;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.StoredObjects;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.utils.IoUtils;

public class EveryTransportGetTest extends AbstractGetBodyTest<ConfiguredClient> {

    private static final Reader<ConfiguredClient> READER = (c, request) -> {
        if (c.asyncClient() == null) {
            try (ResponseInputStream<GetObjectResponse> in = c.client().getObject(request)) {
                return IoUtils.toByteArray(in);
            }
        }
        return FutureWait.await(c.asyncClient().getObject(request, AsyncResponseTransformer.toBytes())).asByteArray();
    };

    static Stream<Arguments> getObject_wholeObjectOnEveryTransport_matchesIntegrityModel() {
        return Sweep.clients()
                .group(HttpClientFeature.class, AllNonCrt.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(StoredObjects.shapes(StoredObject.Shape.SINGLE_PUT_CRC32, StoredObject.Shape.MPU_CRC32_COMPOSITE))
                .with(ChecksumModeOption.both())
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void getObject_wholeObjectOnEveryTransport_matchesIntegrityModel(ClientConfig config, StoredObject object, ChecksumModeOption checksumMode) {
        ConfiguredClient c = client(config);
        wholeObject(config, c, object, checksumMode, READER);
    }
}
