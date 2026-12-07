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

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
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
import software.amazon.awssdk.s3.mockserver.testarchive.ChecksumModeOption;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.StoredObjects;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

public class GetConditionalHeadersOnSplitDownloadTest extends AbstractGetBodyTest<S3AsyncClient> {

    private static final Logger LOG =
            LogManager.getLogger(GetConditionalHeadersOnSplitDownloadTest.class);

    private static final String STALE_ETAG = "\"00000000000000000000000000000000\"";
    private static final String OTHER_ETAG = "\"11111111111111111111111111111111\"";

    static Stream<Arguments> splitSweep() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, NettyNio.class, CrtCreate.class)
                .feature(MultipartFeature.class, MultipartFeature.EnabledDefault.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(StoredObjects.shapes(StoredObject.Shape.MPU_CRC32_COMPOSITE))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("splitSweep")
    void getObject_callerIfMatchOnSplitDownload_preservedOnEveryRequestIncludingAnchor(ClientConfig config,
                                                                   StoredObject object) {
        S3AsyncClient s3 = asyncClient(config);
        List<CapturedRequest> requests = downloadAndCapture(s3, object,
                b -> b.ifMatch(object.eTag()));

        assertThat(requests.size()).as(() -> "expected a split download, saw " + requests.size() + " request(s)")
                .isGreaterThan(1);
        for (CapturedRequest request : requests) {
            List<String> ifMatch = request.headers().get("If-Match");
            assertThat(ifMatch).as(() -> "every request must carry the caller's If-Match — including "
                    + "the anchor, which is unconditioned when the caller sets nothing: "
                    + describe(request)).isNotNull();
            assertThat(ifMatch.size()).as(() -> "expected a single If-Match value, saw " + ifMatch + " on "
                            + describe(request)).isEqualTo(1);
            assertThat(ifMatch.get(0)).as(() -> "the caller's ETag must be the one on the wire: " + describe(request))
                    .isEqualTo(object.eTag());
        }
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("splitSweep")
    void getObject_callerStaleIfMatchOnSplitDownload_refusedAtAnchorBeforeAnyChunk(ClientConfig config,
                                                              StoredObject object) {
        S3AsyncClient s3 = asyncClient(config);
        GetMockResponders.register(mockServer(), KEY, object);
        GetObjectRequest request = requestFor(ChecksumModeOption.UNSET,
                b -> b.ifMatch(STALE_ETAG));

        Throwable thrown = null;
        try {
            FutureWait.await(s3.getObject(request, AsyncResponseTransformer.toBytes()));
        } catch (Throwable t) {
            thrown = t;
        }
        Throwable raised = thrown;
        assertThat(raised).as("a stale If-Match must be refused rather than replaced by the "
                + "SDK's own").isNotNull();
        assertThat(mentionsPreconditionFailure(raised))
                .as(() -> "expected the 412 the caller's own condition earned, got: " + raised).isTrue();

        GetVerifiers.awaitQuiescence(mockServer());
        List<CapturedRequest> requests = mockServer().requests();
        assertThat(requests.size()).as(() -> "the download must stop at the anchor: " + describeAll(requests)).isEqualTo(1);
        assertThat(requests.get(0).header("If-Match")).as("the anchor carried the caller's value, not one of the SDK's choosing")
                .isEqualTo(STALE_ETAG);
        LOG.info("stale If-Match refused at the anchor after {} request(s): {}",
                requests.size(), describeAll(requests));

        mockServer().clearExchanges();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("splitSweep")
    void getObject_callerMatchingIfNoneMatchOnSplitDownload_refusedAtAnchorNotReadAsEmpty(ClientConfig config,
                                                                            StoredObject object) {
        S3AsyncClient s3 = asyncClient(config);
        GetMockResponders.register(mockServer(), KEY, object);
        GetObjectRequest request = requestFor(ChecksumModeOption.UNSET,
                b -> b.ifNoneMatch(object.eTag()));

        byte[] readBytes = null;
        Throwable thrown = null;
        try {
            readBytes = FutureWait.await(s3.getObject(request, AsyncResponseTransformer.toBytes())).asByteArray();
        } catch (Throwable t) {
            thrown = t;
        }
        byte[] returned = readBytes;
        Throwable raised = thrown;

        GetVerifiers.awaitQuiescence(mockServer());
        List<CapturedRequest> requests = mockServer().requests();
        LOG.info("matching If-None-Match: {} request(s), outcome {}", requests.size(),
                raised == null ? "RETURNED " + (returned == null ? "null" : returned.length + " bytes")
                        : raised.toString());

        assertThat(raised).as(() -> "a 304 carries no bytes, so the download cannot succeed — it "
                + "returned " + (returned == null ? "null" : returned.length + " bytes")
                + " instead of failing, which for a split download means an empty chunk was "
                + "reassembled into a short object with no error").isNotNull();
        assertThat(statusOf(raised)).as(() -> "expected the 304 to surface with its own status, got: " + raised).isEqualTo(304);
        assertThat(requests.size()).as(() -> "the 304 lands on the anchor, so no chunk should follow it: "
                        + describeAll(requests)).isEqualTo(1);
        assertThat(requests.get(0).header("If-None-Match")).as("the anchor carried the caller's condition unchanged")
                .isEqualTo(object.eTag());

        mockServer().clearExchanges();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("splitSweep")
    void getObject_otherConditionalsOnSplitDownload_replicatedOntoEveryChunkWithSdkIfMatch(ClientConfig config,
                                                                            StoredObject object) {
        S3AsyncClient s3 = asyncClient(config);
        assertPreservedOnEveryChunk(s3, object, "If-None-Match", OTHER_ETAG,
                b -> b.ifNoneMatch(OTHER_ETAG));
        assertPreservedOnEveryChunk(s3, object, "If-Unmodified-Since",
                "Tue, 01 Jan 2030 00:00:00 GMT",
                b -> b.ifUnmodifiedSince(Instant.parse("2030-01-01T00:00:00Z")));
        assertPreservedOnEveryChunk(s3, object, "If-Modified-Since",
                "Sat, 01 Jan 2000 00:00:00 GMT",
                b -> b.ifModifiedSince(Instant.parse("2000-01-01T00:00:00Z")));
    }

    private void assertPreservedOnEveryChunk(S3AsyncClient s3, StoredObject object, String header,
                                             String expected,
                                             UnaryOperator<GetObjectRequest.Builder> apply) {
        List<CapturedRequest> requests = downloadAndCapture(s3, object, apply);
        assertThat(requests.size()).as(() -> header + ": expected a split download, saw " + requests.size() + " request(s)")
                .isGreaterThan(1);

        for (CapturedRequest request : requests) {
            assertThat(request.header(header)).as(() -> header + " must reach every request of the split, missing on "
                            + describe(request)).isEqualTo(expected);
        }

        List<CapturedRequest> unconditioned = requests.stream()
                .filter(r -> !r.headers().containsKey("If-Match"))
                .collect(Collectors.toList());
        assertThat(unconditioned.size()).as(() -> header + ": the SDK's own If-Match should still cover every chunk after the "
                        + "anchor, so exactly one request should lack it; saw "
                        + unconditioned.size() + " of " + requests.size() + " in "
                        + describeAll(requests)).isEqualTo(1);
        assertThat(unconditioned.get(0).toString())
                .as(() -> header + ": the request lacking If-Match must be the anchor, i.e. the first one")
                .isEqualTo(requests.get(0).toString());
        for (CapturedRequest request : requests) {
            if (request.headers().containsKey("If-Match")) {
                assertThat(request.header("If-Match"))
                        .as(() -> header + ": the SDK's If-Match must still name the anchor's ETag on "
                                + describe(request)).isEqualTo(object.eTag());
            }
        }
        LOG.info("{} reached all {} request(s), alongside the SDK's If-Match on {}",
                header, requests.size(), requests.size() - 1);
    }

    private List<CapturedRequest> downloadAndCapture(S3AsyncClient s3, StoredObject object,
                                                     UnaryOperator<GetObjectRequest.Builder> apply) {
        GetMockResponders.register(mockServer(), KEY, object);
        GetObjectRequest request = requestFor(ChecksumModeOption.UNSET, apply);

        byte[] read = readOrFail(s3, request, (client, req) ->
                FutureWait.await(client.getObject(req, AsyncResponseTransformer.toBytes())).asByteArray(),
                "conditional split download");
        assertThat(read.length).as(() -> "a condition that holds must not change what is returned").isEqualTo(object.size());

        GetVerifiers.awaitQuiescence(mockServer());
        List<CapturedRequest> requests = mockServer().requests();
        List<CapturedRequest> copy = Collections.unmodifiableList(new ArrayList<>(requests));
        mockServer().clearPendingResponses();
        mockServer().clearExchanges();
        return copy;
    }

    private static int statusOf(Throwable raised) {
        for (Throwable t = raised; t != null && t != t.getCause(); t = t.getCause()) {
            if (t instanceof S3Exception) {
                return ((S3Exception) t).statusCode();
            }
        }
        return -1;
    }

    private static boolean mentionsPreconditionFailure(Throwable raised) {
        for (Throwable t = raised; t != null && t != t.getCause(); t = t.getCause()) {
            if (t instanceof S3Exception && ((S3Exception) t).statusCode() == 412) {
                return true;
            }
            String message = t.getMessage() == null ? "" : t.getMessage().toLowerCase(java.util.Locale.ROOT);
            if (message.contains("precondition") || message.contains("412")) {
                return true;
            }
        }
        return false;
    }

    private static String describe(CapturedRequest request) {
        return request.method()
                + (request.queryParameters().containsKey("partNumber")
                        ? " partNumber=" + request.queryParameter("partNumber") : "")
                + (request.headers().containsKey("Range") ? " " + request.header("Range") : "");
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
