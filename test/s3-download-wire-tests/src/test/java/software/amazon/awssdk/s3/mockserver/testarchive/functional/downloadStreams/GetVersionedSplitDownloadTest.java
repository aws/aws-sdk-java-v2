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

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.CrtCreate;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.NettyNio;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetVerifiers;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.StoredObject;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.VersionedObject;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.StoredObjects;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

public class GetVersionedSplitDownloadTest extends AbstractGetBodyTest<S3AsyncClient> {

    private static final Logger LOG =
            LogManager.getLogger(GetVersionedSplitDownloadTest.class);

    private static final int SIZE = 24 * 1024 * 1024;
    private static final int PART_SIZE = 8 * 1024 * 1024;

    static Stream<Arguments> versionedSplitSweep() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, NettyNio.class, CrtCreate.class)
                .feature(MultipartFeature.class, MultipartFeature.EnabledDefault.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(StoredObjects.shapes(SIZE, PART_SIZE, StoredObject.Shape.MPU_CRC32_COMPOSITE))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("versionedSplitSweep")
    void getObject_withVersionIdOnSplitDownload_versionIdReachesEveryRequest(ClientConfig config, StoredObject object) {
        S3AsyncClient s3 = asyncClient(config);
        VersionedObject stack = stackFor(object);
        StoredObject pinned = stack.versions().get(0);
        assertThat(stack.current().size()).as("the pinned version must differ from the current one or this proves nothing")
                .isNotEqualTo(pinned.size());
        GetMockResponders.register(mockServer(), KEY, stack);

        byte[] read = readOrFail(s3, requestForVersion(pinned.versionId()), toBytes(),
                "version-pinned split download");
        assertSameBytes(pinned, read, "the pinned version");

        GetVerifiers.awaitQuiescence(mockServer());
        List<CapturedRequest> requests = mockServer().requests();
        assertThat(requests.size()).as(() -> "expected a split download, saw " + requests.size() + " request(s)")
                .isGreaterThan(1);
        for (CapturedRequest request : requests) {
            assertThat(versionIdOf(request)).as(() -> "every request of the split must carry the caller's versionId — a chunk "
                            + "without it reads the CURRENT version and the result is a mixture of "
                            + "two versions: " + describe(request)).isEqualTo(pinned.versionId());
        }
        LOG.info("versionId reached all {} request(s) of the split: {}",
                requests.size(), describeAll(requests));

        mockServer().clearExchanges();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("versionedSplitSweep")
    void getObject_pinnedVersionNewVersionWrittenMidDownload_returnsPinnedVersionWhole(ClientConfig config,
                                                                  StoredObject object) {
        S3AsyncClient s3 = asyncClient(config);
        VersionedObject before = stackBefore(object);
        StoredObject pinned = before.current();
        VersionedObject after = stackFor(object);
        GetMockResponders.registerSwitchingAfterFirstRequest(mockServer(), KEY, before, after);

        byte[] read = readOrFail(s3, requestForVersion(pinned.versionId()), toBytes(),
                "pinned split download across a mid-download write");
        assertSameBytes(pinned, read, "the pinned version, across a mid-download write");

        GetVerifiers.awaitQuiescence(mockServer());
        LOG.info("pinned read survived a mid-download new version: {} request(s)",
                mockServer().requestCount());
        mockServer().clearExchanges();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("versionedSplitSweep")
    void getObject_noVersionIdNewVersionWrittenMidDownload_refusedRatherThanMixed(ClientConfig config,
                                                                        StoredObject object) {
        S3AsyncClient s3 = asyncClient(config);
        VersionedObject before = stackBefore(object);
        VersionedObject after = stackFor(object);
        assertThat(after.current().eTag()).as("the new version must have a different ETag or If-Match could not notice it")
                .isNotEqualTo(before.current().eTag());
        GetMockResponders.registerSwitchingAfterFirstRequest(mockServer(), KEY, before, after);

        byte[] readBytes = null;
        Throwable thrown = null;
        try {
            readBytes = toBytes().read(s3, requestForVersion(null));
        } catch (Throwable t) {
            thrown = t;
        }
        byte[] returned = readBytes;
        Throwable raised = thrown;

        GetVerifiers.awaitQuiescence(mockServer());
        List<CapturedRequest> requests = mockServer().requests();
        long conditioned = requests.stream()
                .filter(r -> r.headers().containsKey("If-Match"))
                .count();
        LOG.info("unpinned read across a mid-download new version: {} request(s), {} conditioned, "
                        + "outcome {}", requests.size(), conditioned,
                raised == null ? "RETURNED " + (returned == null ? "null" : returned.length + " bytes")
                        : raised.toString());

        assertThat(raised).as(() -> "a new version arrived mid-download and the unpinned read "
                + "returned " + (returned == null ? "no" : String.valueOf(returned.length))
                + " bytes without error — of " + requests.size() + " request(s), " + conditioned
                + " carried If-Match. An unconditioned split download reassembles two versions into "
                + "one plausible-looking object, which is the outcome this suite exists to rule out").isNotNull();
        assertThat(mentionsPreconditionFailure(raised))
                .as(() -> "expected the 412 the SDK's own If-Match earned, got: " + causeChain(raised)).isTrue();
        assertThat(conditioned >= requests.size() - 1)
                .as(() -> "every request after the anchor must be conditioned on the anchor's ETag; only "
                        + conditioned + " of " + requests.size() + " were: " + describeAll(requests)).isTrue();

        mockServer().clearExchanges();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("versionedSplitSweep")
    void getObject_unpinnedVersionedSplitDownload_anchorVersionIdNotPinnedOnLaterChunks(ClientConfig config, StoredObject object) {
        S3AsyncClient s3 = asyncClient(config);
        VersionedObject stack = stackBefore(object);
        GetMockResponders.register(mockServer(), KEY, stack);

        byte[] read = readOrFail(s3, requestForVersion(null), toBytes(), "unpinned split download");
        assertSameBytes(stack.current(), read, "the current version");

        GetVerifiers.awaitQuiescence(mockServer());
        List<CapturedRequest> requests = mockServer().requests();
        assertThat(requests.size()).as(() -> "expected a split download, saw " + requests.size() + " request(s)")
                .isGreaterThan(1);
        List<CapturedRequest> pinned = requests.stream()
                .filter(r -> versionIdOf(r) != null)
                .collect(Collectors.toList());
        assertThat(pinned.stream().map(GetVersionedSplitDownloadTest::describe).collect(Collectors.toList()))
                .as(() -> "the SDK does not pin the anchor's version id onto later chunks — if this now "
                        + "fails, the SDK has started doing so, which is a strengthening: every "
                        + "unpinned split download became a snapshot read. Update this test and "
                        + "getObject_noVersionIdNewVersionWrittenMidDownload_refusedRatherThanMixed together, "
                        + "since the latter's 412 would no longer happen").isEmpty();

        long conditioned = requests.stream()
                .filter(r -> r.headers().containsKey("If-Match"))
                .count();
        assertThat(conditioned).as(() -> "with no versionId pinned, If-Match on every request after the anchor is the "
                        + "ONLY thing keeping the split consistent: " + describeAll(requests)).isEqualTo(requests.size() - 1);

        mockServer().clearExchanges();
    }

    private static VersionedObject stackFor(StoredObject object) {
        return VersionedObject.withSyntheticVersionIds(
                object, AsyncGetBodyAutoParallelTest.replacementFor(object));
    }

    private static VersionedObject stackBefore(StoredObject object) {
        return VersionedObject.withSyntheticVersionIds(object);
    }

    private GetObjectRequest requestForVersion(String versionId) {
        return versionedRequest(builder -> versionId == null
                ? builder
                : builder.versionId(versionId));
    }

    private GetObjectRequest versionedRequest(UnaryOperator<GetObjectRequest.Builder> parameterize) {
        return parameterize.apply(
                GetObjectRequest.builder().bucket(versionedBucket()).key(KEY)).build();
    }

    private static Reader<S3AsyncClient> toBytes() {
        return (client, request) ->
                FutureWait.await(client.getObject(request, AsyncResponseTransformer.toBytes())).asByteArray();
    }

    private static void assertSameBytes(StoredObject expected, byte[] read, String what) {
        assertThat(read.length).as(() -> what + ": unexpected number of bytes returned (" + expected.describe() + ")")
                .isEqualTo(expected.size());
        assertThat(sha256(read)).as(() -> what + ": the bytes returned are not " + expected.describe()
                        + " — a split download that read more than one version would look like this")
                                .isEqualTo(expected.payload().sha256());
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required of every JVM", e);
        }
    }

    private static String versionIdOf(CapturedRequest request) {
        List<String> values = request.queryParameters().get("versionId");
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    private static boolean mentionsPreconditionFailure(Throwable raised) {
        for (Throwable t = raised; t != null && t != t.getCause(); t = t.getCause()) {
            if (t instanceof S3Exception && ((S3Exception) t).statusCode() == 412) {
                return true;
            }
            String message = t.getMessage() == null
                    ? "" : t.getMessage().toLowerCase(Locale.ROOT);
            if (message.contains("precondition") || message.contains("412")) {
                return true;
            }
        }
        return false;
    }

    private static String causeChain(Throwable raised) {
        StringBuilder sb = new StringBuilder();
        for (Throwable t = raised; t != null && t != t.getCause(); t = t.getCause()) {
            sb.append("\n  ").append(t);
        }
        return sb.toString();
    }

    private static String describe(CapturedRequest request) {
        return request.method()
                + (request.queryParameters().containsKey("partNumber")
                        ? " partNumber=" + request.queryParameter("partNumber") : "")
                + (request.headers().containsKey("Range") ? " " + request.header("Range") : "")
                + " versionId=" + versionIdOf(request);
    }

    private static String describeAll(List<CapturedRequest> requests) {
        StringBuilder sb = new StringBuilder();
        for (CapturedRequest request : requests) {
            sb.append("\n  ").append(describe(request))
                    .append(" If-Match=").append(request.headers().get("If-Match"));
        }
        return sb.toString();
    }
}
