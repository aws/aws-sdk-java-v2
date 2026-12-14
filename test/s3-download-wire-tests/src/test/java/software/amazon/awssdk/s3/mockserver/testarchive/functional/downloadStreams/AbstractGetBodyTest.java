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

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ClientKind;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.ResponseChecksumValidationFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.ExchangeState;
import software.amazon.awssdk.s3.mockserver.server.Request;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.GatedResponder;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetVerifiers;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.StoredObject;
import software.amazon.awssdk.s3.mockserver.testarchive.ChecksumModeOption;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

abstract class AbstractGetBodyTest<C> extends S3TestBase {

    private static final Logger LOG = LogManager.getLogger(AbstractGetBodyTest.class);

    protected static final String KEY = "get-body/object";

    protected static final int MD5_SUFFIX = 16;

    protected interface Reader<C> {
        byte[] read(C client, GetObjectRequest request) throws Exception;
    }

    protected void wholeObject(ClientConfig config, C client, StoredObject object, ChecksumModeOption checksumMode,
                               Reader<C> reader) {
        runGet(config, client, object, checksumMode, 0, object.size(), null, builder -> builder, reader,
                GetVerifiers.Scope.WHOLE_OBJECT);
    }

    protected void partNumber(ClientConfig config, C client, StoredObject object, ChecksumModeOption checksumMode,
                              int part, Reader<C> reader) {
        runGet(config, client, object, checksumMode, object.partOffset(part), object.partLength(part), part,
                request -> request.partNumber(part), reader, GetVerifiers.Scope.PART_NUMBER);
    }

    protected void range(ClientConfig config, C client, StoredObject object, ChecksumModeOption checksumMode,
                         int offset, int length, Reader<C> reader) {
        runGet(config, client, object, checksumMode, offset, length, null,
                request -> request.range(byteRange(offset, length)), reader,
                GetVerifiers.Scope.RANGE);
    }

    protected static GetVerifiers.Integrity expectedIntegrity(ClientConfig config, ChecksumModeOption checksumMode,
                                                              StoredObject object, GetVerifiers.Scope scope,
                                                              Integer part, int offset, int length) {
        boolean validates = config.value(ResponseChecksumValidationFeature.class)
                != ResponseChecksumValidation.WHEN_REQUIRED;
        boolean crt = config.kind() == ClientKind.CRT;
        boolean storedChecksum = checksumMode.enabled() || (crt && validates);
        boolean transferMd5 = !crt && !checksumMode.enabled() && validates;
        return GetVerifiers.integrityOf(object, scope, part, offset, length, storedChecksum, transferMd5);
    }

    protected void runGet(ClientConfig config, C client, StoredObject object, ChecksumModeOption checksumMode,
                          int offset, int length, Integer part,
                          UnaryOperator<GetObjectRequest.Builder> parameterize,
                          Reader<C> reader, GetVerifiers.Scope expectedScope) {
        GetObjectRequest request = requestFor(checksumMode, parameterize);

        GetMockResponders.register(mockServer(), KEY, object);
        byte[] read = readOrFail(client, request, reader, "clean pass");
        assertThat(read.length).as(() -> "bytes returned by the clean read of " + object.describe()).isEqualTo(length);
        assertThat(read).as(() -> "clean read of " + object.describe() + " returned bytes that differ from the stored object")
                .isEqualTo(object.payload().toByteArray(offset, length));

        GetVerifiers.Read decoded = singleRead(object);
        assertThat(decoded.scope()).as(() -> "decoded scope of " + decoded).isEqualTo(expectedScope);
        assertThat(decoded.offset()).as(() -> "decoded offset of " + decoded).isEqualTo(offset);
        assertThat(decoded.length()).as(() -> "decoded length of " + decoded).isEqualTo(length);
        GetVerifiers.Integrity integrity =
                expectedIntegrity(config, checksumMode, object, expectedScope, part, offset, length);
        assertThat(decoded.integrity()).as(() -> "the read the client sent (" + decoded
                + ") can be checked against " + decoded.integrity() + ", and its configuration ["
                + config.describe() + "], checksumMode=" + checksumMode.label() + ", predicts " + integrity).isEqualTo(integrity);
        assertReadAccountedFor();

        mockServer().clearPendingResponses();
        GetMockResponders.registerCorrupting(mockServer(), KEY, object);
        boolean shouldDetect = integrity == GetVerifiers.Integrity.STORED_CHECKSUM
                || integrity == GetVerifiers.Integrity.TRANSFER_MD5;

        byte[] readBytes = null;
        Throwable thrown = null;
        try {
            readBytes = reader.read(client, request);
        } catch (Throwable t) {
            thrown = t;
        }
        byte[] returned = readBytes;
        Throwable raised = thrown;

        if (shouldDetect) {
            assertThat(raised).as(() -> "expected an integrity failure on a read the response "
                    + "makes verifiable (" + integrity + ") — " + decoded
                    + " on " + object.describe() + ", but the read completed without an error").isNotNull();
            assertIntegrityFailure(raised, integrity, decoded);
            LOG.info("corruption detected as predicted ({}): {}", integrity, raised.toString());
        } else {
            assertNoThrow(raised, () -> "no integrity information is available for this read ("
                    + integrity + "), so expected the read to complete with the altered bytes and"
                    + " no integrity error, but it raised: " + raised);
            assertThat(returned).as("expected bytes to be returned").isNotNull();
            assertThat(returned.length).as("the corrupt read should be the same length").isEqualTo(length);
            byte[] expected = object.payload().toByteArray(offset, length);
            expected[0]++;
            assertThat(returned).as(() -> "the corrupt bytes should have been returned verbatim (" + integrity + ")")
                    .isEqualTo(expected);
        }
        assertReadAccountedFor();
    }

    protected void assertReadAccountedFor() {
        assertTotalRequests(1);
    }

    protected void assertSplitDownloadCorruption(ClientConfig config, ChecksumModeOption checksumMode, C client,
                                                 StoredObject object, GetObjectRequest request,
                                                 List<GetVerifiers.Read> cleanReads, boolean verifiableAsAWhole,
                                                 Reader<C> reader, Runnable afterFailure) {
        List<GetVerifiers.Integrity> expected = new ArrayList<>();
        for (GetVerifiers.Read read : cleanReads) {
            GetVerifiers.Integrity predicted = expectedIntegrity(config, checksumMode, object, read.scope(),
                    read.partNumber(), read.offset(), read.length());
            assertThat(read.integrity()).as(() -> "chunk " + read + " of the split download of " + object.describe()
                    + " asked for what makes it checkable against " + read.integrity() + ", and the configuration ["
                    + config.describe() + "], checksumMode=" + checksumMode.label() + ", predicts " + predicted)
                    .isEqualTo(predicted);
            expected.add(predicted);
        }

        corruptPass(client, object, request, cleanReads, null, expected, verifiableAsAWhole, reader, afterFailure);
        if (cleanReads.size() > 1) {
            List<Integer> targets = new ArrayList<>();
            targets.add(cleanReads.size() - 1);
            if (cleanReads.size() > 2) {
                targets.add(cleanReads.size() / 2);
            }
            for (int target : targets) {
                corruptPass(client, object, request, cleanReads, target, expected, verifiableAsAWhole, reader,
                        afterFailure);
            }
        }
    }

    private void corruptPass(C client, StoredObject object, GetObjectRequest request, List<GetVerifiers.Read> cleanReads,
                             Integer target, List<GetVerifiers.Integrity> expected, boolean verifiableAsAWhole,
                             Reader<C> reader, Runnable afterFailure) {
        mockServer().clearPendingResponses();
        List<GetVerifiers.Read> corrupted = target == null ? cleanReads : Collections.singletonList(cleanReads.get(target));
        if (target == null) {
            GetMockResponders.registerCorrupting(mockServer(), KEY, object);
        } else {
            GetMockResponders.registerCorruptingChunkAt(mockServer(), KEY, object, corrupted.get(0).offset());
        }
        String which = target == null ? "every chunk corrupted"
                : "only chunk " + (target + 1) + " of " + cleanReads.size() + " corrupted (" + corrupted.get(0) + ")";
        boolean shouldDetect = verifiableAsAWhole || corrupted.stream().anyMatch(read -> {
            GetVerifiers.Integrity integrity = expected.get(cleanReads.indexOf(read));
            return integrity == GetVerifiers.Integrity.STORED_CHECKSUM || integrity == GetVerifiers.Integrity.TRANSFER_MD5;
        });

        byte[] readBytes = null;
        Throwable thrown = null;
        try {
            readBytes = reader.read(client, request);
        } catch (Throwable t) {
            thrown = t;
        }
        byte[] returned = readBytes;
        Throwable raised = thrown;

        if (shouldDetect) {
            assertThat(raised).as(() -> which + ": " + (verifiableAsAWhole
                    ? "the configuration makes the client verify this split download as a whole"
                    : "the configuration makes a corrupted chunk verifiable " + expected)
                    + ", so it should raise, but " + object.describe() + " completed without an error").isNotNull();
            GetVerifiers.Read first = corrupted.get(0);
            assertIntegrityFailure(raised, expected.get(cleanReads.indexOf(first)), first);
            LOG.info("split download detected corruption as predicted ({}) {}: {}", which, expected, raised.toString());
            if (afterFailure != null) {
                GetVerifiers.awaitQuiescence(mockServer());
                afterFailure.run();
            }
        } else {
            assertNoThrow(raised, () -> which + ": no corrupted chunk is verifiable under this configuration "
                    + expected + ", so expected the altered bytes back with no integrity error, but it raised: " + raised);
            assertThat(returned).as("expected bytes to be returned").isNotNull();
            assertThat(returned.length).as("the corrupt split download should still reassemble to the full length")
                    .isEqualTo(object.size());
            byte[] bytes = object.payload().toByteArray(0, object.size());
            for (GetVerifiers.Read read : corrupted) {
                bytes[read.offset()]++;
            }
            assertThat(returned).as(() -> which + ": expected the corrupt bytes verbatim, one flipped byte at the head of "
                    + "each corrupted chunk of " + object.describe()).isEqualTo(bytes);
            LOG.info("split download returned the altered bytes with no integrity error, as predicted ({}) {}",
                    which, expected);
        }

        GetVerifiers.awaitQuiescence(mockServer());
        mockServer().clearExchanges();
    }

    protected byte[] readWithTwoHeld(C client, StoredObject object, GetObjectRequest request, Reader<C> reader,
                                     Predicate<Request> eligible, String what) {
        try (GatedResponder gate = GatedResponder.register(mockServer(),
                r -> "GET".equalsIgnoreCase(r.method()) && GetMockResponders.matchesKey(r, KEY) && eligible.test(r),
                GetMockResponders.responderFor(KEY, object))) {
            GetMockResponders.register(mockServer(), KEY, object);
            CompletableFuture<byte[]> download = CompletableFuture.supplyAsync(() -> readOrFail(client, request, reader, what));
            boolean two;
            try {
                two = gate.awaitHeld(2, HOLD_LIMIT);
            } finally {
                gate.release();
            }
            byte[] read;
            try {
                read = FutureWait.await(download);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            } catch (ExecutionException | TimeoutException e) {
                throw new IllegalStateException(what + " did not complete once released", e);
            }
            List<String> held = gate.heldRequests().stream().map(Request::path).collect(Collectors.toList());
            assertThat(held).as(() -> what + " of " + object.describe() + " should have had two eligible requests"
                    + " outstanding at once while the first was held (within " + HOLD_LIMIT + ", "
                    + (two ? "reached" : "not reached") + ")").hasSizeGreaterThanOrEqualTo(2);
            return read;
        }
    }

    private static final Duration HOLD_LIMIT = Duration.ofSeconds(30);

    protected void assertMidDownloadReplacementIsRefused(C client, StoredObject before,
                                                         StoredObject after,
                                                         GetObjectRequest request,
                                                         Reader<C> reader) {
        assertThat(after.eTag()).as("the replacement must have a different ETag or this test proves nothing")
                .isNotEqualTo(before.eTag());

        GetMockResponders.registerSwitchingAfterFirstRequest(mockServer(), KEY, before, after);

        byte[] readBytes = null;
        Throwable thrown = null;
        try {
            readBytes = reader.read(client, request);
        } catch (Throwable t) {
            thrown = t;
        }
        byte[] returned = readBytes;
        Throwable raised = thrown;

        GetVerifiers.awaitQuiescence(mockServer());
        List<CapturedRequest> reads = mockServer().requestsMatching(S3RequestFilters.get());
        long conditioned = reads.stream()
                .filter(read -> read.headers().containsKey("If-Match"))
                .count();
        LOG.info("mid-download replacement: {} GET(s), {} conditioned, outcome {}",
                reads.size(), conditioned, raised == null ? "RETURNED BYTES" : raised.toString());

        assertThat(raised).as(() -> "the object was replaced mid-download (" + before.describe()
                + " → " + after.describe() + ") and the SDK returned "
                + (returned == null ? "no" : String.valueOf(returned.length))
                + " bytes without error. Of " + reads.size() + " GET(s), " + conditioned
                + " carried If-Match — an unconditioned split download can reassemble two different "
                + "objects into one plausible-looking result").isNotNull();

        assertThat(mentionsPreconditionFailure(raised))
                .as(() -> "expected the failure to be the stale If-Match (412 / PreconditionFailed), but "
                        + "the SDK failed for another reason: " + causeChain(raised)).isTrue();

        assertThat(conditioned >= reads.size() - 1)
                .as(() -> "every request after the first should be conditioned on the anchor's ETag; only "
                        + conditioned + " of " + reads.size() + " were: " + reads).isTrue();

        mockServer().clearExchanges();
    }

    private static boolean mentionsPreconditionFailure(Throwable raised) {
        for (Throwable t = raised; t != null && t != t.getCause(); t = t.getCause()) {
            String message = t.getMessage() == null ? "" : t.getMessage().toLowerCase(Locale.ROOT);
            if (message.contains("precondition") || message.contains("412")) {
                return true;
            }
            if (t instanceof S3Exception && ((S3Exception) t).statusCode() == 412) {
                return true;
            }
        }
        return false;
    }

    private static String causeChain(Throwable raised) {
        StringBuilder chain = new StringBuilder();
        for (Throwable t = raised; t != null && t != t.getCause(); t = t.getCause()) {
            chain.append(t).append(" | ");
        }
        return chain.toString();
    }

    protected void assertAbandonedResponseRecorded(StoredObject object) {
        CapturedExchange exchange = mockServer().exchangeMatching(S3RequestFilters.get());
        assertThat(exchange.response().statusCode()).as("the response head was still captured").isEqualTo(200);

        assertThat(contentLength(exchange))
                .as(() -> "the response head should still promise the whole body for " + object.describe())
                .isEqualTo(object.size() + expectedMd5Suffix(exchange));

        byte[] captured = exchange.response().body();
        long streamed = exchange.response().bodyTotalLength();
        long fullLength = object.size() + expectedMd5Suffix(exchange);
        if (exchange.state() == ExchangeState.COMPLETE) {
            assertThat(streamed).as(() -> "a client that drained the abandoned body transferred all of it, so the wire"
                            + " should show the full length for " + object.describe()).isEqualTo(fullLength);
        } else {
            assertThat(streamed).as(() -> "an exchange that is not COMPLETE (" + exchange.state() + ") cannot have streamed more"
                            + " than the full " + fullLength + " bytes; got " + streamed).isLessThanOrEqualTo(fullLength);
        }

        assertThat(captured.length).as(() -> "expected a non-empty captured prefix for " + object.describe()).isGreaterThan(0);
        assertThat(streamed).as(() -> "the streamed count cannot be less than what was captured from it")
                .isGreaterThanOrEqualTo(captured.length);
        byte[] expectedPrefix = object.payload().toByteArray(0, captured.length);
        expectedPrefix[0]++;
        assertThat(captured).as("the captured prefix of an abandoned response must be the bytes actually sent")
                .isEqualTo(expectedPrefix);

        assertTotalRequests(1);
    }

    private static long contentLength(CapturedExchange exchange) {
        return Long.parseLong(exchange.response().header("Content-Length"));
    }

    private static int expectedMd5Suffix(CapturedExchange exchange) {
        return exchange.response().headers().containsKey("x-amz-transfer-encoding") ? MD5_SUFFIX : 0;
    }

    protected static void assertIntegrityFailure(Throwable raised, GetVerifiers.Integrity integrity,
                                                 GetVerifiers.Read read) {
        StringBuilder chain = new StringBuilder();
        for (Throwable t = raised; t != null && t != t.getCause(); t = t.getCause()) {
            chain.append(t).append(" | ");
            String message = t.getMessage() == null ? "" : t.getMessage().toLowerCase(Locale.ROOT);
            if (message.contains("checksum") || message.contains("digest")
                    || message.contains("md5")) {
                return;
            }
        }
        fail("expected an integrity failure for " + read + " (" + integrity
                + "), but the SDK failed for an unrelated reason: " + chain);
    }

    protected static <C> byte[] readOrFail(C client, GetObjectRequest request, Reader<C> reader,
                                           String what) {
        try {
            return reader.read(client, request);
        } catch (Exception e) {
            throw new IllegalStateException(what + " should have succeeded", e);
        }
    }

    protected GetVerifiers.Read singleRead(StoredObject object) {
        List<GetVerifiers.Read> reads = GetVerifiers.reads(mockServer(), object);
        assertThat(reads.size()).as(() -> "expected exactly one GET, saw " + reads).isEqualTo(1);
        return reads.get(0);
    }

    protected GetObjectRequest requestFor(ChecksumModeOption checksumMode,
            UnaryOperator<GetObjectRequest.Builder> parameterize) {
        GetObjectRequest.Builder builder = GetObjectRequest.builder().bucket(bucket()).key(KEY);
        return checksumMode.apply(parameterize.apply(builder)).build();
    }

    protected static String byteRange(int offset, int length) {
        return "bytes=" + offset + "-" + (offset + length - 1);
    }

    protected static void assertNoThrow(Throwable raised, Supplier<String> message) {
        if (raised != null) {
            fail(message.get());
        }
    }
}
