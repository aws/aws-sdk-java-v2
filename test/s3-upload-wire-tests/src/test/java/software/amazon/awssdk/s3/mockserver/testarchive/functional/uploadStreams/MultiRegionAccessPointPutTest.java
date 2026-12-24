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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.ChecksumCalculationFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuVerifiers;
import software.amazon.awssdk.s3.mockserver.testarchive.Dimension;
import software.amazon.awssdk.s3.mockserver.testarchive.ResolvedTarget;
import software.amazon.awssdk.s3.mockserver.testarchive.S3Target;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.MultiRegionRequests;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.Payloads;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ChecksumAlgorithm;

public class MultiRegionAccessPointPutTest extends S3TestBase {

    private static final String KEY = "upload-streams/multi-region-access-point";

    private static final int SMALL = 1024;

    private static final int ABOVE = 9 * 1024 * 1024;

    private static final int PART_SIZE = 8 * 1024 * 1024;

    private static final String CRC32_VALUE = "AAAAAA==";

    static Stream<Arguments> putObject_syncThroughMultiRegionAccessPoint_isSignedWithSigV4a() {
        return Sweep.clients()
                .group(HttpClientFeature.class, HttpClientFeature.AllSync.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_syncThroughMultiRegionAccessPoint_isSignedWithSigV4a(ClientConfig config) {
        S3Client s3 = syncClient(config);
        ResolvedTarget mrap = target(S3Target.MRAP_ARN);
        Payload payload = payload(SMALL);
        PutMpuMockResponders.registerAll(mockServer(), false, accessPointsWithMultiRegion());

        s3.putObject(b -> b.bucket(mrap.bucket()).key(KEY), RequestBody.fromBytes(payload.toByteArray()));

        MultiRegionRequests.assertEveryRequestSignedWithSigV4a(mockServer(), mrap, KEY);
        PutMpuVerifiers.assertSimplePut(mockServer(), payload, 1);
    }

    static Stream<Arguments> putObject_asyncBelowAndAboveThresholdThroughMultiRegionAccessPoint_signsEveryRequestWithSigV4a() {
        return Sweep.clients()
                .group(HttpClientFeature.class, HttpClientFeature.AllAsyncNonCrt.class)
                .feature(MultipartFeature.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(Payloads.sizes(SMALL, ABOVE))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_asyncBelowAndAboveThresholdThroughMultiRegionAccessPoint_signsEveryRequestWithSigV4a(
            ClientConfig config, int payloadSize) throws Exception {
        ConfiguredClient c = client(config);
        ResolvedTarget mrap = target(S3Target.MRAP_ARN);
        Payload payload = payload(payloadSize);
        PutMpuMockResponders.registerAll(mockServer(), false, accessPointsWithMultiRegion());

        FutureWait.await(c.asyncClient().putObject(b -> b.bucket(mrap.bucket()).key(KEY),
                AsyncRequestBody.fromBytes(payload.toByteArray())));

        PutMpuVerifiers.awaitQuiescence(mockServer());
        MultiRegionRequests.assertEveryRequestSignedWithSigV4a(mockServer(), mrap, KEY);
        if (isMultipart(c) && payloadSize > PART_SIZE) {
            MultiRegionRequests.assertMultipartAnswersNameTheRoutedBucket(mockServer(), mrap, bucket(), KEY);
            PutMpuVerifiers.assertPartsAtSize(payload, PutMpuVerifiers.latestAttemptPerPart(mockServer()), PART_SIZE);
            PutMpuVerifiers.assertMultipartUpload(mockServer(), payload);
        } else {
            PutMpuVerifiers.assertSimplePut(mockServer(), payload, 1);
        }
    }

    static Stream<Arguments> putObject_retriedThroughMultiRegionAccessPoint_isSignedAgainAndReplaysTheBody() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.Apache.class, HttpClientFeature.NettyNio.class,
                        HttpClientFeature.AwsCrtAsync.class)
                .feature(MultipartFeature.class)
                .feature(RetryFeature.class, RetryFeature.Default.class)
                .with(Payloads.sizes(SMALL, ABOVE))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_retriedThroughMultiRegionAccessPoint_isSignedAgainAndReplaysTheBody(ClientConfig config,
                                                                                      int payloadSize)
            throws Exception {
        ConfiguredClient c = client(config);
        ResolvedTarget mrap = target(S3Target.MRAP_ARN);
        Payload payload = payload(payloadSize);
        PutMpuMockResponders.registerRetryableErrorOnce(mockServer(), r -> "PUT".equals(r.method()));
        PutMpuMockResponders.registerAll(mockServer(), false, accessPointsWithMultiRegion());

        if (c.asyncClient() != null) {
            FutureWait.await(c.asyncClient().putObject(b -> b.bucket(mrap.bucket()).key(KEY),
                    AsyncRequestBody.fromBytes(payload.toByteArray())));
        } else {
            c.client().putObject(b -> b.bucket(mrap.bucket()).key(KEY), RequestBody.fromBytes(payload.toByteArray()));
        }

        PutMpuVerifiers.awaitQuiescence(mockServer());
        MultiRegionRequests.assertEveryRequestSignedWithSigV4a(mockServer(), mrap, KEY);
        List<CapturedRequest> puts = mockServer().requestsMatching(S3RequestFilters.put());
        List<CapturedRequest> retries = new ArrayList<>();
        for (CapturedRequest put : puts) {
            if (put.isRetry()) {
                retries.add(put);
            }
        }
        assertThat(retries).as(() -> "exactly one retried PUT among " + puts).hasSize(1);
        CapturedRequest retry = retries.get(0);
        CapturedRequest first = null;
        for (CapturedRequest put : puts) {
            if (!put.isRetry() && put.queryParameters().equals(retry.queryParameters())) {
                first = put;
            }
        }
        assertThat(first).as(() -> "the first attempt of the retried " + retry.queryParameters()).isNotNull();
        assertThat(retry.header("Authorization")).as("the retry signs its attempt count")
                .containsPattern("SignedHeaders=[^,]*\\bamz-sdk-request\\b");
        assertThat(retry.header("amz-sdk-request")).as("the retry's attempt count")
                .isNotEqualTo(first.header("amz-sdk-request"));
        assertThat(retry.fullBodyDigest()).as("the retry carries the first attempt's bytes")
                .isEqualTo(first.fullBodyDigest());
        if (isMultipart(c) && payloadSize > PART_SIZE) {
            PutMpuVerifiers.assertMultipartUpload(mockServer(), payload);
        } else {
            PutMpuVerifiers.assertSimplePut(mockServer(), payload, 2);
        }
    }

    static Stream<Arguments> putObject_checksumModeThroughMultiRegionAccessPoint_sendsTheChecksumItSigns() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.Apache.class, HttpClientFeature.NettyNio.class,
                        HttpClientFeature.AwsCrtAsync.class)
                .feature(ChecksumCalculationFeature.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(algorithms())
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_checksumModeThroughMultiRegionAccessPoint_sendsTheChecksumItSigns(ClientConfig config,
                                                                                    Algorithm algorithm)
            throws Exception {
        ConfiguredClient c = client(config);
        ResolvedTarget mrap = target(S3Target.MRAP_ARN);
        Payload payload = payload(SMALL);
        PutMpuMockResponders.registerAll(mockServer(), false, accessPointsWithMultiRegion());

        if (c.asyncClient() != null) {
            FutureWait.await(c.asyncClient().putObject(b -> b.bucket(mrap.bucket()).key(KEY)
                    .checksumAlgorithm(algorithm.value()), AsyncRequestBody.fromBytes(payload.toByteArray())));
        } else {
            c.client().putObject(b -> b.bucket(mrap.bucket()).key(KEY).checksumAlgorithm(algorithm.value()),
                    RequestBody.fromBytes(payload.toByteArray()));
        }

        MultiRegionRequests.assertEveryRequestSignedWithSigV4a(mockServer(), mrap, KEY);
        CapturedRequest put = mockServer().requests().get(0);
        boolean whenRequired = config.category(ChecksumCalculationFeature.class)
                instanceof ChecksumCalculationFeature.WhenRequired;
        if (algorithm.value() == null && whenRequired) {
            assertThat(put.header("x-amz-content-sha256")).isEqualTo("UNSIGNED-PAYLOAD");
            assertThat(put.headers().get("x-amz-trailer")).as("no trailer").isNull();
            assertThat(put.header("Content-Length")).isEqualTo(String.valueOf(SMALL));
        } else {
            String trailer = "x-amz-checksum-" + (algorithm.value() == null ? "crc32"
                    : algorithm.value().toString().toLowerCase(Locale.ROOT));
            assertThat(put.header("x-amz-content-sha256")).isEqualTo("STREAMING-UNSIGNED-PAYLOAD-TRAILER");
            assertThat(put.header("x-amz-trailer")).isEqualTo(trailer);
            assertThat(put.trailingHeaders().get(trailer)).as(() -> "the " + trailer + " trailer").isNotNull();
            assertThat(put.header("x-amz-decoded-content-length")).isEqualTo(String.valueOf(SMALL));
            assertThat(put.headers().get("Content-Encoding")).as("the SigV4A chunked signer adds no Content-Encoding")
                    .isNull();
        }
        PutMpuVerifiers.assertSimplePut(mockServer(), payload, 1);
    }

    static Stream<Arguments> putObject_checksumValueThroughMultiRegionAccessPoint_isSentAsAHeader() {
        return Sweep.clients()
                .group(HttpClientFeature.class, HttpClientFeature.AllNonCrt.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_checksumValueThroughMultiRegionAccessPoint_isSentAsAHeader(ClientConfig config) throws Exception {
        ConfiguredClient c = client(config);
        ResolvedTarget mrap = target(S3Target.MRAP_ARN);
        Payload payload = payload(SMALL);
        PutMpuMockResponders.registerAll(mockServer(), false, accessPointsWithMultiRegion());

        if (c.asyncClient() != null) {
            FutureWait.await(c.asyncClient().putObject(b -> b.bucket(mrap.bucket()).key(KEY).checksumCRC32(CRC32_VALUE),
                    AsyncRequestBody.fromBytes(payload.toByteArray())));
        } else {
            c.client().putObject(b -> b.bucket(mrap.bucket()).key(KEY).checksumCRC32(CRC32_VALUE),
                    RequestBody.fromBytes(payload.toByteArray()));
        }

        MultiRegionRequests.assertEveryRequestSignedWithSigV4a(mockServer(), mrap, KEY);
        CapturedRequest put = mockServer().requests().get(0);
        assertThat(put.header("x-amz-checksum-crc32")).isEqualTo(CRC32_VALUE);
        assertThat(put.header("x-amz-content-sha256")).isEqualTo("UNSIGNED-PAYLOAD");
        PutMpuVerifiers.assertSimplePut(mockServer(), payload, 1);
    }

    static Stream<Arguments> putObject_asyncUnknownLengthThroughMultiRegionAccessPoint_isRefusedAsToABucket() {
        return Sweep.clients()
                .group(HttpClientFeature.class, HttpClientFeature.AllAsyncNonCrt.class)
                .feature(MultipartFeature.class, MultipartFeature.Disabled.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void putObject_asyncUnknownLengthThroughMultiRegionAccessPoint_isRefusedAsToABucket(ClientConfig config) {
        ConfiguredClient c = client(config);
        ResolvedTarget mrap = target(S3Target.MRAP_ARN);
        Payload payload = payload(SMALL);
        PutMpuMockResponders.registerAll(mockServer(), false, accessPointsWithMultiRegion());

        ExecutionException failed = expectThrows(ExecutionException.class, () -> FutureWait.await(c.asyncClient()
                .putObject(b -> b.bucket(mrap.bucket()).key(KEY),
                        AsyncRequestBody.fromPublisher(AsyncRequestBody.fromBytes(payload.toByteArray())))));

        assertThat(failed.getCause()).isInstanceOf(SdkClientException.class);
        assertThat(failed.getCause().getMessage()).contains("Content-Length header must be specified");
        assertSettledRequestCount(0);
    }

    private static boolean isMultipart(ConfiguredClient c) {
        return c.config().category(MultipartFeature.class) instanceof MultipartFeature.EnabledDefault;
    }

    private static Dimension<Algorithm> algorithms() {
        return Dimension.of("checksum", Algorithm::toString, Arrays.asList(new Algorithm(null),
                new Algorithm(ChecksumAlgorithm.CRC32), new Algorithm(ChecksumAlgorithm.CRC32_C),
                new Algorithm(ChecksumAlgorithm.SHA256), new Algorithm(ChecksumAlgorithm.CRC64_NVME)));
    }

    static final class Algorithm {
        private final ChecksumAlgorithm value;

        Algorithm(ChecksumAlgorithm value) {
            this.value = value;
        }

        ChecksumAlgorithm value() {
            return value;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Algorithm && ((Algorithm) o).value == value;
        }

        @Override
        public int hashCode() {
            return value == null ? 0 : value.hashCode();
        }

        @Override
        public String toString() {
            return value == null ? "none" : value.toString();
        }
    }
}
