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


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.time.Duration;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.ResponseChecksumValidationFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.AllAsyncNonCrt;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.NettyNio;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.StoredObject;
import software.amazon.awssdk.s3.mockserver.testarchive.ChecksumModeOption;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.Downloads;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.StoredObjects;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.utils.IoUtils;

public class AsyncGetBodyTest extends AbstractGetBodyTest<S3AsyncClient> {

    static Stream<Arguments> asyncGetSweep() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, NettyNio.class)
                .feature(ResponseChecksumValidationFeature.class,
                        ResponseChecksumValidationFeature.Unset.class, ResponseChecksumValidationFeature.WhenRequired.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(StoredObjects.shapes(StoredObject.Shape.values()))
                .with(ChecksumModeOption.both())
                .arguments();
    }

    static Stream<Arguments> transportSweep() {
        return Sweep.clients()
                .group(HttpClientFeature.class, AllAsyncNonCrt.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(StoredObjects.shapes(StoredObject.Shape.SINGLE_PUT_CRC32, StoredObject.Shape.MPU_CRC32_COMPOSITE))
                .with(ChecksumModeOption.both())
                .arguments();
    }

    private static final Reader<S3AsyncClient> AS_BYTES = (client, request) ->
            FutureWait.await(client.getObject(request, AsyncResponseTransformer.toBytes())).asByteArray();

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("asyncGetSweep")
    void getObject_toBytes_matchesIntegrityModel(ClientConfig config, StoredObject object,
                            ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        wholeObject(config, s3, object, checksumMode, AS_BYTES);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("asyncGetSweep")
    void getObject_toBlockingInputStream_matchesIntegrityModel(ClientConfig config, StoredObject object,
                                          ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        wholeObject(config, s3, object, checksumMode, (client, request) -> {
            try (ResponseInputStream<GetObjectResponse> in = FutureWait.await(client.getObject(request,
                    AsyncResponseTransformer.toBlockingInputStream()))) {
                return IoUtils.toByteArray(in);
            }
        });
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("asyncGetSweep")
    void getObject_toPublisher_matchesIntegrityModel(ClientConfig config, StoredObject object,
                                ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        wholeObject(config, s3, object, checksumMode, (client, request) ->
                Downloads.drain(FutureWait.await(client.getObject(request, AsyncResponseTransformer.toPublisher()))));
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("asyncGetSweep")
    void getObject_toPublisherWithTimeout_matchesIntegrityModel(ClientConfig config, StoredObject object,
                                           ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        wholeObject(config, s3, object, checksumMode, (client, request) -> Downloads.drain(FutureWait.await(client.getObject(request,
                AsyncResponseTransformer.toPublisher(Duration.ofMinutes(1))))));
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("asyncGetSweep")
    void getObject_rangeAlignedToPart_matchesIntegrityModel(ClientConfig config, StoredObject object,
                            ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        range(config, s3, object, checksumMode, object.partOffset(1), object.partLength(1), AS_BYTES);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("asyncGetSweep")
    void getObject_rangeNotAlignedToPart_matchesIntegrityModel(ClientConfig config, StoredObject object,
                               ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        int offset = 1000;
        int length = Math.min(object.partLength(1), object.size() - offset);
        range(config, s3, object, checksumMode, offset, length, AS_BYTES);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("asyncGetSweep")
    void getObject_rangeCoveringWholeObject_matchesIntegrityModel(ClientConfig config, StoredObject object,
                                  ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        range(config, s3, object, checksumMode, 0, object.size(), AS_BYTES);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("asyncGetSweep")
    void getObject_partNumberFirstPart_matchesIntegrityModel(ClientConfig config, StoredObject object,
                             ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        partNumber(config, s3, object, checksumMode, 1, AS_BYTES);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("asyncGetSweep")
    void getObject_partNumberLastPart_matchesIntegrityModel(ClientConfig config, StoredObject object,
                            ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        partNumber(config, s3, object, checksumMode, object.partCount(), AS_BYTES);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("transportSweep")
    void getObject_toBlockingInputStreamAbandonedUnread_corruptionGoesUnnoticed(ClientConfig config, StoredObject object,
                                            ChecksumModeOption checksumMode) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        GetObjectRequest request = requestFor(checksumMode, builder -> builder);
        GetMockResponders.registerCorrupting(mockServer(), KEY, object);

        try (ResponseInputStream<GetObjectResponse> in = FutureWait.await(s3.getObject(request,
                AsyncResponseTransformer.toBlockingInputStream()))) {
            assertThat(in.response()).as("the response head should still be available").isNotNull();
        } catch (IOException e) {
            throw new IllegalStateException("closing an abandoned stream should not fail", e);
        } catch (RuntimeException e) {
            fail("an abandoned stream must not raise an integrity error, but got: " + e);
        }

        assertAbandonedResponseRecorded(object);
    }


}
