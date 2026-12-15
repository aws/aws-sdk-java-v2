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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.ResponseChecksumValidationFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.CrtCreate;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.NettyNio;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetVerifiers;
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

public class AsyncGetBodyAutoParallelCrtTest extends AbstractGetBodyTest<S3AsyncClient> {

    private static final Logger LOG = LogManager.getLogger(AsyncGetBodyAutoParallelCrtTest.class);

    private static final int SIZE = 50 * 1024 * 1024;
    private static final int DEFAULT_PART_SIZE = 8 * 1024 * 1024;
    private static final int NON_ALIGNED_PART_SIZE = 10 * 1024 * 1024;

    static Stream<Arguments> crtAutoParallelSweep() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, CrtCreate.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(StoredObjects.shapes(SIZE, StoredObject.DEFAULT_PART_SIZE, StoredObject.Shape.values()))
                .with(ChecksumModeOption.both())
                .arguments();
    }

    static Stream<Arguments> plainAsyncContrastSweep() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, NettyNio.class)
                .feature(MultipartFeature.class, MultipartFeature.EnabledDefault.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(StoredObjects.shapes(SIZE, NON_ALIGNED_PART_SIZE,
                        StoredObject.Shape.MPU_CRC32_COMPOSITE, StoredObject.Shape.MPU_CRC64_FULL_OBJECT))
                .with(ChecksumModeOption.both())
                .arguments();
    }

    static Stream<Arguments> defaultUploadLayoutSweep() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, CrtCreate.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(StoredObjects.shapes(SIZE, DEFAULT_PART_SIZE,
                        StoredObject.Shape.MPU_CRC32_COMPOSITE, StoredObject.Shape.MPU_CRC64_FULL_OBJECT))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("crtAutoParallelSweep")
    void getObject_toBytesOnCrt_splitsIntoParallelRanges(ClientConfig config, StoredObject object, ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        assertRangedSplit(s3, object, checksumMode, (client, req) ->
                FutureWait.await(client.getObject(req, AsyncResponseTransformer.toBytes())).asByteArray());
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("crtAutoParallelSweep")
    void getObject_toDestinationPathOnCrt_splitsIntoParallelRanges(ClientConfig config, StoredObject object, ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        assertRangedSplit(s3, object, checksumMode, (client, req) ->
                intoTempFile(file -> FutureWait.await(client.getObject(req, file))));
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("crtAutoParallelSweep")
    void getObject_toFileOnCrt_splitsIntoParallelRanges(ClientConfig config, StoredObject object, ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        assertRangedSplit(s3, object, checksumMode, (client, req) ->
                intoTempFile(file ->
                        FutureWait.await(client.getObject(req, AsyncResponseTransformer.toFile(file)))));
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("crtAutoParallelSweep")
    void getObject_toBlockingInputStreamOnCrt_splitsIntoParallelRanges(ClientConfig config, StoredObject object,
                                          ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        assertRangedSplit(s3, object, checksumMode, (client, req) -> {
            try (ResponseInputStream<GetObjectResponse> in = FutureWait.await(client.getObject(req,
                    AsyncResponseTransformer.toBlockingInputStream()))) {
                return IoUtils.toByteArray(in);
            }
        });
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("crtAutoParallelSweep")
    void getObject_toPublisherOnCrt_splitsIntoParallelRanges(ClientConfig config, StoredObject object,
                                ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        assertRangedSplit(s3, object, checksumMode, (client, req) ->
                Downloads.drain(FutureWait.await(client.getObject(req, AsyncResponseTransformer.toPublisher()))));
    }

    private void assertRangedSplit(S3AsyncClient s3, StoredObject object,
                                   ChecksumModeOption checksumMode, Reader<S3AsyncClient> reader) {
        GetObjectRequest request = requestFor(checksumMode, builder -> builder);
        byte[] read = readWithTwoHeld(s3, object, request, reader, r -> r.headers().containsKey("Range"),
                "whole-object managed-CRT download");
        assertThat(read).as(() -> "the CRT split download of " + object.describe() + " must reassemble the object")
                .isEqualTo(object.payload().toByteArray(0, object.size()));

        GetVerifiers.awaitQuiescence(mockServer());
        List<GetVerifiers.Read> reads = GetVerifiers.latestAttemptPerScope(mockServer(), object);
        int concurrency = CapturedExchange.maxConcurrency(mockServer().exchanges());
        LOG.info("{} ({}): {} range read(s), max concurrency {}",
                object.describe(), checksumMode, reads.size(), concurrency);

        assertThat(reads.size()).as(() -> "expected the managed CRT client to auto-split the whole-object read of "
                        + object.describe() + " into several GETs, but it issued " + reads.size()
                        + ": " + reads).isGreaterThan(1);
        assertThat(concurrency).as(() -> "the CRT client should fetch the " + reads.size() + " split ranges of "
                        + object.describe() + " in parallel, but they never overlapped "
                        + "(max concurrency 1): " + reads).isGreaterThan(1);
        GetVerifiers.assertRangedDownloadCovers(mockServer(), object);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("crtAutoParallelSweep")
    void getObject_crtSplitDownloadCorrupted_detectionMatchesModel(ClientConfig config, StoredObject object,
                                 ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        GetObjectRequest request = requestFor(checksumMode, builder -> builder);
        Reader<S3AsyncClient> reader = (client, req) ->
                FutureWait.await(client.getObject(req, AsyncResponseTransformer.toBytes())).asByteArray();

        GetMockResponders.register(mockServer(), KEY, object);
        readOrFail(s3, request, reader, "clean pass of the CRT split download");
        GetVerifiers.awaitQuiescence(mockServer());
        List<GetVerifiers.Read> cleanReads = GetVerifiers.latestAttemptPerScope(mockServer(), object);
        assertThat(cleanReads.size()).as(() -> "the clean pass should have split " + object.describe() + ", saw " + cleanReads)
                .isGreaterThan(1);
        boolean verifiableAsAWhole = crtValidates(config, checksumMode)
                && object.checksumType() == StoredObject.ChecksumType.FULL_OBJECT;
        assertThat(probeReportedFullObjectChecksum(mockServer().exchanges()))
                .as(() -> "the HeadObject probe reported a FULL_OBJECT checksum to verify " + object.describe()
                        + " against, as the configuration [" + config.describe() + "], checksumMode="
                        + checksumMode.label() + " predicts (" + verifiableAsAWhole + ")")
                .isEqualTo(verifiableAsAWhole);
        mockServer().clearExchanges();

        assertSplitDownloadCorruption(config, checksumMode, s3, object, request, cleanReads, verifiableAsAWhole, reader,
                null);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("crtAutoParallelSweep")
    void getObject_crtSplitDownloadToFileCorrupted_failsAndRemovesFileWhenDetected(ClientConfig config, StoredObject object, ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        GetObjectRequest request = requestFor(checksumMode, builder -> builder);
        AtomicReference<Path> destination = new AtomicReference<>();
        Reader<S3AsyncClient> reader = (client, req) -> {
            Path file = Downloads.freshFile("crt-split-to-file-");
            destination.set(file);
            FutureWait.await(client.getObject(req, file));
            try {
                return Files.readAllBytes(file);
            } finally {
                Payload.deleteQuietly(file);
            }
        };
        Runnable removed = () -> {
            Path file = destination.get();
            try {
                assertThat(file).as(() -> "the failed download of " + object.describe()
                        + " should have removed the file (the overload's failure behaviour is DELETE)").doesNotExist();
            } finally {
                Payload.deleteQuietly(file);
            }
        };

        GetMockResponders.register(mockServer(), KEY, object);
        readOrFail(s3, request, reader, "clean pass of the split download to a file");
        GetVerifiers.awaitQuiescence(mockServer());
        List<GetVerifiers.Read> cleanReads = GetVerifiers.latestAttemptPerScope(mockServer(), object);
        assertThat(cleanReads.size()).as(() -> "the clean pass should split " + object.describe() + ", saw " + cleanReads)
                .isGreaterThan(1);
        boolean verifiableAsAWhole = crtValidates(config, checksumMode)
                && object.checksumType() == StoredObject.ChecksumType.FULL_OBJECT;
        mockServer().clearExchanges();

        assertSplitDownloadCorruption(config, checksumMode, s3, object, request, cleanReads, verifiableAsAWhole, reader,
                removed);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("crtAutoParallelSweep")
    void getObject_crtSplitDownload_everyRangeIfMatchesProbeETag(ClientConfig config, StoredObject object,
                                                ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        GetMockResponders.register(mockServer(), KEY, object);
        readOrFail(s3, requestFor(checksumMode, builder -> builder), (client, req) ->
                        FutureWait.await(client.getObject(req, AsyncResponseTransformer.toBytes())).asByteArray(),
                "whole-object managed-CRT download");
        GetVerifiers.awaitQuiescence(mockServer());

        List<CapturedRequest> gets = mockServer().requestsMatching(S3RequestFilters.get());
        assertThat(gets.size()).as(() -> "expected a split, saw " + gets.size() + " GET(s)").isGreaterThan(1);
        for (CapturedRequest get : gets) {
            assertThat(get.header("If-Match")).as(() -> "every ranged GET must be conditioned on the probe's ETag, saw "
                            + get.headers()).isEqualTo(object.eTag());
        }

        GetVerifiers.assertRangedDownloadCovers(mockServer(), object);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("crtAutoParallelSweep")
    void getObject_objectReplacedAfterCrtProbe_downloadIsRefused(ClientConfig config, StoredObject object,
                                            ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        assertMidDownloadReplacementIsRefused(s3, object,
                AsyncGetBodyAutoParallelTest.replacementFor(object),
                requestFor(checksumMode, builder -> builder), (client, req) ->
                        FutureWait.await(client.getObject(req, AsyncResponseTransformer.toBytes())).asByteArray());
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("defaultUploadLayoutSweep")
    void getObject_crtDefaultUploadLayout_readsBackOnMatchingBoundaries(ClientConfig config, StoredObject object) {
        S3AsyncClient s3 = asyncClient(config);
        List<CapturedExchange> exchanges = downloadViaPath(s3, object, ChecksumModeOption.UNSET);

        assertThat(exchanges.stream().anyMatch(AsyncGetBodyAutoParallelCrtTest::hasPartNumber))
                .as(() -> "CRT should still not use partNumber even when its grid matches the stored "
                        + "layout — it estimates the part size from the ETag: " + exchanges).isFalse();

        List<long[]> ranges = rangeWindows(exchanges);
        assertContiguouslyCovers(ranges, object);
        assertThat(ranges.size()).as(() -> "an object stored at the default " + DEFAULT_PART_SIZE + "-byte part size should "
                        + "be read back as one range per stored part (" + object.partCount() + "), saw "
                        + show(ranges)).isEqualTo(object.partCount());
        for (int i = 0; i < ranges.size(); i++) {
            long offset = ranges.get(i)[0];
            long length = ranges.get(i)[1];
            long expected = Math.min((long) DEFAULT_PART_SIZE, object.size() - offset);
            assertThat(offset).as(() -> "range " + offset + " is not on the stored 8 MiB grid: " + show(ranges))
                    .isEqualTo((long) i * DEFAULT_PART_SIZE);
            assertThat(length).as(() -> "range at " + offset + " should be " + expected + " bytes to land on one "
                            + "stored part, saw " + length + ": " + show(ranges)).isEqualTo(expected);
        }
        mockServer().clearExchanges();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("plainAsyncContrastSweep")
    void getObject_plainAsyncContrast_usesPartNumberWithoutHead(ClientConfig config, StoredObject object,
                                        ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        List<CapturedExchange> exchanges = downloadViaPath(s3, object, checksumMode);

        assertThat(exchanges.stream().anyMatch(e -> isMethod(e, "HEAD")))
                .as(() -> "the plain-async client should not issue a HEAD probe, but did: " + exchanges).isFalse();
        assertThat(exchanges.stream().allMatch(AsyncGetBodyAutoParallelCrtTest::hasPartNumber))
                .as(() -> "the plain-async client should fetch every part by partNumber, but saw: " + exchanges).isTrue();
        GetVerifiers.assertPartNumberDownloadCovers(mockServer(), object);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("defaultUploadLayoutSweep")
    void getObject_crtDefaultPartSize_verifiabilityDependsOnChecksumType(ClientConfig config, StoredObject object) {
        S3AsyncClient s3 = asyncClient(config);
        List<GetVerifiers.Read> reads = downloadReadsChecksumEnabled(s3, object);
        if (object.checksumType() == StoredObject.ChecksumType.COMPOSITE) {
            GetVerifiers.assertEveryReadVerifiableAgainstStoredChecksum(mockServer(), object);
        } else {
            assertNoReadVerifiable(reads, object);
            mockServer().clearExchanges();
        }
    }

    private static byte[] intoTempFile(FileDownload download) throws Exception {
        Path file = Downloads.freshFile("mockserver-crt-autoparallel-");
        try {
            download.into(file);
            return Files.readAllBytes(file);
        } finally {
            Payload.deleteQuietly(file);
        }
    }

    private interface FileDownload {
        void into(Path file) throws Exception;
    }

    private List<CapturedExchange> downloadViaPath(S3AsyncClient s3, StoredObject object,
                                                   ChecksumModeOption checksumMode) {
        GetObjectRequest request = requestFor(checksumMode, builder -> builder);
        GetMockResponders.register(mockServer(), KEY, object);
        try {
            intoTempFile(file -> FutureWait.await(s3.getObject(request, file)));
        } catch (Exception e) {
            throw new IllegalStateException("download of " + object.describe() + " failed", e);
        }
        GetVerifiers.awaitQuiescence(mockServer());
        List<CapturedExchange> exchanges = mockServer().exchanges();
        LOG.info("{} ({}): {}", object.describe(), checksumMode,
                exchanges.stream().map(e -> e.request().method()
                        + (hasPartNumber(e) ? " partNumber=" + e.request().queryParameter("partNumber")
                        : e.request().optionalHeader("Range").map(r -> " " + r).orElse(""))).collect(Collectors.toList()));
        return exchanges;
    }

    private List<GetVerifiers.Read> downloadReadsChecksumEnabled(S3AsyncClient s3, StoredObject object) {
        downloadViaPath(s3, object, ChecksumModeOption.ENABLED);
        List<GetVerifiers.Read> reads = GetVerifiers.reads(mockServer(), object);
        LOG.info("{}: reads {}", object.describe(), reads);
        return reads;
    }

    private static boolean probeReportedFullObjectChecksum(List<CapturedExchange> exchanges) {
        return exchanges.stream()
                .filter(e -> isMethod(e, "HEAD") && e.response() != null)
                .anyMatch(e -> e.response().optionalHeader("x-amz-checksum-type")
                        .filter(StoredObject.ChecksumType.FULL_OBJECT.name()::equals)
                        .isPresent());
    }

    private static boolean crtValidates(ClientConfig config, ChecksumModeOption checksumMode) {
        return checksumMode.enabled() || config.value(ResponseChecksumValidationFeature.class)
                != ResponseChecksumValidation.WHEN_REQUIRED;
    }

    private static boolean isMethod(CapturedExchange e, String method) {
        return method.equalsIgnoreCase(e.request().method());
    }

    private static boolean hasPartNumber(CapturedExchange e) {
        return e.request().queryParameters().containsKey("partNumber");
    }

    private static List<long[]> rangeWindows(List<CapturedExchange> exchanges) {
        List<long[]> windows = new ArrayList<>();
        for (CapturedExchange e : exchanges) {
            if (isMethod(e, "GET")) {
                e.request().optionalHeader("Range").ifPresent(range -> {
                    String spec = range.substring(range.indexOf('=') + 1);
                    String[] bounds = spec.split("-");
                    long first = Long.parseLong(bounds[0].trim());
                    long last = Long.parseLong(bounds[1].trim());
                    windows.add(new long[]{first, last - first + 1});
                });
            }
        }
        windows.sort((a, b) -> Long.compare(a[0], b[0]));
        return windows;
    }

    private static void assertContiguouslyCovers(List<long[]> ranges, StoredObject object) {
        assertThat(ranges).as(() -> "no Range GETs captured for " + object.describe()).isNotEmpty();
        long expected = 0;
        for (long[] r : ranges) {
            long at = expected;
            assertThat(r[0]).as(() -> "ranges must tile the object with no gap/overlap; expected next at " + at
                            + " but got " + show(ranges)).isEqualTo(at);
            expected = r[0] + r[1];
        }
        long covered = expected;
        assertThat(covered).as(() -> "ranges must cover the whole " + object.size() + "-byte object: " + show(ranges))
                .isEqualTo(object.size());
    }

    private static void assertNoReadVerifiable(List<GetVerifiers.Read> reads, StoredObject object) {
        assertThat(reads.stream().noneMatch(r -> r.integrity() == GetVerifiers.Integrity.STORED_CHECKSUM))
                .as(() -> "expected no ranged read of " + object.describe() + " to be verifiable against "
                        + "the stored checksum, but at least one was: " + reads).isTrue();
    }

    private static String show(List<long[]> ranges) {
        StringBuilder sb = new StringBuilder("[");
        for (long[] r : ranges) {
            sb.append('[').append(r[0]).append(',').append(r[0] + r[1]).append(") ");
        }
        return sb.append(']').toString();
    }
}
