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
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.NettyNio;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.Request;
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

public class AsyncGetBodyAutoParallelTest extends AbstractGetBodyTest<S3AsyncClient> {

    private static final int SIZE = 20 * 1024 * 1024;

    private static final Logger LOG = LogManager.getLogger(AsyncGetBodyAutoParallelTest.class);

    static Stream<Arguments> autoParallelSweep() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, NettyNio.class)
                .feature(MultipartFeature.class, MultipartFeature.EnabledDefault.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(StoredObjects.shapes(SIZE, StoredObject.DEFAULT_PART_SIZE, StoredObject.Shape.values()))
                .with(ChecksumModeOption.both())
                .arguments();
    }

    static Stream<Arguments> multipartOnlySweep() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, NettyNio.class)
                .feature(MultipartFeature.class, MultipartFeature.EnabledDefault.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(StoredObjects.shapes(SIZE, StoredObject.DEFAULT_PART_SIZE,
                        StoredObject.Shape.MPU_CRC32_COMPOSITE, StoredObject.Shape.MPU_CRC64_FULL_OBJECT))
                .with(ChecksumModeOption.both())
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("autoParallelSweep")
    void getObject_multipartToBytes_fetchesPartsSequentially(ClientConfig config, StoredObject object, ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        assertSplitByStoredPart(s3, object, checksumMode, Concurrency.SEQUENTIAL, (client, req) ->
                FutureWait.await(client.getObject(req, AsyncResponseTransformer.toBytes())).asByteArray());
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("autoParallelSweep")
    void getObject_multipartToDestinationPath_fetchesPartsInParallel(ClientConfig config, StoredObject object, ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        assertSplitByStoredPart(s3, object, checksumMode, Concurrency.PARALLEL, (client, req) ->
                intoTempFile(file -> FutureWait.await(client.getObject(req, file))));
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("autoParallelSweep")
    void getObject_multipartToFile_fetchesPartsInParallel(ClientConfig config, StoredObject object, ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        assertSplitByStoredPart(s3, object, checksumMode, Concurrency.PARALLEL, (client, req) ->
                intoTempFile(file ->
                        FutureWait.await(client.getObject(req, AsyncResponseTransformer.toFile(file)))));
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("autoParallelSweep")
    void getObject_multipartToBlockingInputStream_fetchesPartsSequentially(ClientConfig config, StoredObject object,
                                          ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        assertSplitByStoredPart(s3, object, checksumMode, Concurrency.SEQUENTIAL, (client, req) -> {
            try (ResponseInputStream<GetObjectResponse> in = FutureWait.await(client.getObject(req,
                    AsyncResponseTransformer.toBlockingInputStream()))) {
                return IoUtils.toByteArray(in);
            }
        });
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("autoParallelSweep")
    void getObject_multipartToPublisher_fetchesPartsSequentially(ClientConfig config, StoredObject object,
                                ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        assertSplitByStoredPart(s3, object, checksumMode, Concurrency.SEQUENTIAL, (client, req) ->
                Downloads.drain(FutureWait.await(client.getObject(req, AsyncResponseTransformer.toPublisher()))));
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("autoParallelSweep")
    void getObject_multipartSplitDownloadCorrupted_detectionMatchesModel(ClientConfig config, StoredObject object,
                                 ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        GetObjectRequest request = requestFor(checksumMode, builder -> builder);
        Reader<S3AsyncClient> reader = (client, req) ->
                FutureWait.await(client.getObject(req, AsyncResponseTransformer.toBytes())).asByteArray();

        GetMockResponders.register(mockServer(), KEY, object);
        readOrFail(s3, request, reader, "clean pass of the split download");
        GetVerifiers.awaitQuiescence(mockServer());
        List<GetVerifiers.Read> cleanReads = GetVerifiers.latestAttemptPerScope(mockServer(), object);
        assertThat(cleanReads.size()).as(() -> "the clean pass should split " + object.describe() + " by stored part, saw "
                        + cleanReads).isEqualTo(object.partCount());
        assertTotalRequests(cleanReads.size());

        assertSplitDownloadCorruption(config, checksumMode, s3, object, request, cleanReads, false, reader, null);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("autoParallelSweep")
    void getObject_multipartSplitDownloadToFileCorrupted_failsAndRemovesFileWhenDetected(ClientConfig config, StoredObject object, ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        GetObjectRequest request = requestFor(checksumMode, builder -> builder);
        AtomicReference<Path> destination = new AtomicReference<>();
        Reader<S3AsyncClient> reader = (client, req) -> {
            Path file = Downloads.freshFile("async-split-to-file-");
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
                .isGreaterThan(object.partCount() - 1);
        boolean verifiableAsAWhole = false;
        mockServer().clearExchanges();

        assertSplitDownloadCorruption(config, checksumMode, s3, object, request, cleanReads, verifiableAsAWhole, reader,
                removed);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("autoParallelSweep")
    void getObject_multipartSplitDownload_partsAfterFirstIfMatchAnchorETag(ClientConfig config, StoredObject object,
                                                             ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        GetMockResponders.register(mockServer(), KEY, object);
        readOrFail(s3, requestFor(checksumMode, builder -> builder), (client, req) ->
                        FutureWait.await(client.getObject(req, AsyncResponseTransformer.toBytes())).asByteArray(),
                "whole-object multipart download");
        GetVerifiers.awaitQuiescence(mockServer());

        List<CapturedRequest> gets = mockServer().requestsMatching(S3RequestFilters.get());
        assertThat(gets.size()).as(() -> "expected one GET per stored part, saw " + gets.size()).isEqualTo(object.partCount());

        List<CapturedRequest> unconditioned = gets.stream()
                .filter(get -> !get.headers().containsKey("If-Match"))
                .collect(Collectors.toList());
        assertThat(unconditioned.size()).as(() -> "exactly one request — the anchor — should be unconditioned, saw "
                        + unconditioned.size() + " of " + gets.size()).isEqualTo(1);
        assertThat(unconditioned.get(0).queryParameter("partNumber"))
                .as("the unconditioned request must be partNumber=1, the anchor").isEqualTo("1");

        for (CapturedRequest get : gets) {
            if (get.headers().containsKey("If-Match")) {
                assertThat(get.header("If-Match")).as("every conditioned part must name the object's own ETag")
                        .isEqualTo(object.eTag());
            }
        }

        GetVerifiers.assertPartNumberDownloadCovers(mockServer(), object);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("multipartOnlySweep")
    void getObject_objectReplacedAfterAnchor_downloadIsRefused(ClientConfig config, StoredObject object,
                                            ChecksumModeOption checksumMode) {
        S3AsyncClient s3 = asyncClient(config);
        assertMidDownloadReplacementIsRefused(s3, object, replacementFor(object),
                requestFor(checksumMode, builder -> builder), (client, req) ->
                        FutureWait.await(client.getObject(req, AsyncResponseTransformer.toBytes())).asByteArray());
    }

    static StoredObject replacementFor(StoredObject object) {
        return object.shape().create(object.size() / 2, Math.max(object.partSize(), 1));
    }

    private enum Concurrency { PARALLEL, SEQUENTIAL }

    private void assertSplitByStoredPart(S3AsyncClient s3, StoredObject object,
                                         ChecksumModeOption checksumMode, Concurrency expected,
                                         Reader<S3AsyncClient> reader) {
        GetObjectRequest request = requestFor(checksumMode, builder -> builder);
        boolean gated = expected == Concurrency.PARALLEL && object.partCount() > 2;
        byte[] read;
        if (gated) {
            read = readWithTwoHeld(s3, object, request, reader, r -> partNumberOf(r) >= 2, "whole-object multipart download");
        } else {
            GetMockResponders.register(mockServer(), KEY, object);
            read = readOrFail(s3, request, reader, "whole-object multipart download");
        }
        assertThat(read.length).as(() -> "reassembled length of the split download of " + object.describe())
                .isEqualTo(object.size());
        assertThat(read).as(() -> "the split download of " + object.describe() + " must reassemble the object")
                .isEqualTo(object.payload().toByteArray(0, object.size()));

        GetVerifiers.awaitQuiescence(mockServer());
        List<GetVerifiers.Read> reads = GetVerifiers.latestAttemptPerScope(mockServer(), object);
        int concurrency = CapturedExchange.maxConcurrency(mockServer().exchanges());
        LOG.info("{} ({}): {} distinct read(s), max concurrency {}, expected {}",
                object.describe(), checksumMode, reads.size(), concurrency, expected);

        assertThat(reads.size()).as(() -> "the part-based downloader issues one partNumber GET per stored part of "
                        + object.describe() + ", so a " + object.partCount() + "-part object should "
                        + "produce " + object.partCount() + " read(s), but saw: " + reads).isEqualTo(object.partCount());

        assertConcurrency(object, expected, concurrency);

        GetVerifiers.assertPartNumberDownloadCovers(mockServer(), object);
    }

    private static void assertConcurrency(StoredObject object, Concurrency expected, int observed) {
        if (object.partCount() == 1) {
            assertThat(observed).as(() -> "a single-part object is a single request, so its download cannot be "
                            + "concurrent regardless of overload — " + object.describe()).isEqualTo(1);
            return;
        }
        if (expected == Concurrency.PARALLEL) {
            assertThat(observed).as(() -> "this overload should fetch the " + object.partCount() + " parts of "
                            + object.describe() + " in parallel, but the part GETs never overlapped "
                            + "(max concurrency 1)").isGreaterThan(1);
        } else {
            assertThat(observed).as(() -> "this overload should fetch the parts of " + object.describe()
                            + " sequentially, but " + observed + " part GETs were in flight at once").isEqualTo(1);
        }
    }


    private static final Pattern PART_NUMBER = Pattern.compile("[?&]partNumber=(\\d+)");

    private static int partNumberOf(Request request) {
        Matcher m = PART_NUMBER.matcher(request.path());
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private static byte[] intoTempFile(FileDownload download) throws Exception {
        Path file = Downloads.freshFile("mockserver-async-autoparallel-");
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
}
