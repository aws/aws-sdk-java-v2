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

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.ResponseChecksumValidationFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetVerifiers;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.StoredObject;
import software.amazon.awssdk.s3.mockserver.testarchive.ChecksumModeOption;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.StoredObjects;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.utils.IoUtils;

public class AsyncGetBodyCrtTest extends AbstractGetBodyTest<S3AsyncClient> {

    private static final int SIZE = 1024 * 1024;

    static Stream<Arguments> crtGetSweep() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.CrtCreate.class)
                .feature(ResponseChecksumValidationFeature.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(StoredObjects.shapes(SIZE, SIZE, StoredObject.Shape.values()))
                .with(ChecksumModeOption.both())
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("crtGetSweep")
    void getObject_crtWholeObjectToBytes_matchesIntegrityModel(ClientConfig config, StoredObject object,
                            ChecksumModeOption checksumMode) {
        ConfiguredClient configured = client(config);
        wholeObjectAsCrtReadsIt(configured, object, checksumMode, (client, request) ->
                FutureWait.await(client.getObject(request, AsyncResponseTransformer.toBytes())).asByteArray());
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("crtGetSweep")
    void getObject_crtWholeObjectToBlockingInputStream_matchesIntegrityModel(ClientConfig config, StoredObject object,
                                          ChecksumModeOption checksumMode) {
        ConfiguredClient configured = client(config);
        wholeObjectAsCrtReadsIt(configured, object, checksumMode, (client, request) -> {
            try (ResponseInputStream<GetObjectResponse> in = FutureWait.await(client.getObject(request,
                    AsyncResponseTransformer.toBlockingInputStream()))) {
                return IoUtils.toByteArray(in);
            }
        });
    }

    private void wholeObjectAsCrtReadsIt(ConfiguredClient configured, StoredObject object,
                                         ChecksumModeOption checksumMode,
                                         Reader<S3AsyncClient> reader) {
        runGet(configured.config(), configured.asyncClient(), object, checksumMode, 0, object.size(), null,
                builder -> builder, reader, GetVerifiers.Scope.RANGE);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("crtGetSweep")
    void getObject_crtCleanRead_rewritesRequestPerChecksumValidation(ClientConfig config, StoredObject object,
                               ChecksumModeOption checksumMode) {
        ConfiguredClient configured = client(config);
        boolean willValidate = crtWillValidate(configured, checksumMode);

        GetMockResponders.register(mockServer(), KEY, object);
        byte[] read = readOrFail(configured.asyncClient(),
                requestFor(checksumMode, builder -> builder),
                (client, request) -> FutureWait.await(client.getObject(request,
                        AsyncResponseTransformer.toBytes())).asByteArray(),
                "clean read");
        assertThat(read.length).as(() -> "bytes read from " + object.describe()).isEqualTo(object.size());

        GetVerifiers.awaitQuiescence(mockServer());

        List<CapturedRequest> all = mockServer().requests();
        List<GetVerifiers.Read> reads = GetVerifiers.reads(mockServer(), object);
        assertThat(reads.size()).as(() -> "expected exactly one GET, saw " + reads).isEqualTo(1);
        GetVerifiers.Read only = reads.get(0);

        assertThat(only.scope()).as("CRT reads a whole object by sending a Range, not an unscoped GET")
                .isEqualTo(GetVerifiers.Scope.RANGE);
        assertThat(only.offset()).as(() -> "the range should start at 0, saw " + only).isEqualTo(0);
        assertThat(only.length()).as(() -> "the window should resolve to the whole object once S3 clamps CRT's "
                        + "over-long range, saw " + only).isEqualTo(object.size());
        assertThat(only.request().headers()).as(() -> "CRT never uses the append-md5 transfer checksum, saw "
                        + only.request().headers()).doesNotContainKey("x-amz-te");

        assertThat(only.checksumMode()).as(() -> "CRT should carry x-amz-checksum-mode exactly when it means to validate; "
                        + "caller asked for checksumMode=" + checksumMode + " with "
                        + configured.config().describe()).isEqualTo(willValidate);
        long heads = all.stream().filter(S3RequestFilters.head()).count();
        assertThat(heads).as(() -> "CRT probes with a HeadObject exactly when it means to validate, saw " + all)
                .isEqualTo(willValidate ? 1 : 0);
        if (willValidate) {
            assertThat(S3RequestFilters.head().test(all.get(0))).as(() -> "the HEAD must come first, saw " + all).isTrue();
        }

        assertReadAccountedFor();
    }

    private static boolean crtWillValidate(ConfiguredClient configured,
                                           ChecksumModeOption checksumMode) {
        ResponseChecksumValidation configuredValidation =
                configured.value(ResponseChecksumValidationFeature.class);
        return checksumMode.enabled()
                || configuredValidation != ResponseChecksumValidation.WHEN_REQUIRED;
    }

    @Override
    protected void assertReadAccountedFor() {
        GetVerifiers.awaitQuiescence(mockServer());
        List<CapturedRequest> gets = mockServer().requestsMatching(S3RequestFilters.get());
        assertThat(gets.size()).as(() -> "expected exactly one GET — more would mean CRT split the read: "
                        + mockServer().requests()).isEqualTo(1);
        boolean validating = gets.get(0).headers().containsKey("x-amz-checksum-mode");
        long heads = mockServer().requestsMatching(S3RequestFilters.head()).size();
        assertThat(heads).as(() -> "the HeadObject probe should be present exactly when the GET asks for a "
                        + "checksum: " + mockServer().requests()).isEqualTo(validating ? 1 : 0);
        assertTotalRequests(1 + (int) heads);
    }
}
