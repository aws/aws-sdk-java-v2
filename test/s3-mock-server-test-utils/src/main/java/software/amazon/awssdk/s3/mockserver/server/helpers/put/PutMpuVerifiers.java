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

package software.amazon.awssdk.s3.mockserver.server.helpers.put;


import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.S3Server;

public final class PutMpuVerifiers {

    private static final long QUIESCENCE_IDLE_MILLIS = 500;
    private static final long QUIESCENCE_TIMEOUT_MILLIS = 15_000;

    private PutMpuVerifiers() {
    }

    public static void awaitQuiescence(S3Server server) {
        server.awaitQuiescence(QUIESCENCE_IDLE_MILLIS, QUIESCENCE_TIMEOUT_MILLIS);
    }

    public static void assertMultipartUpload(S3Server server, Payload payload) {
        awaitQuiescence(server);
        assertMultipartOpened(server, payload.size());
        assertThat(server.requestsMatching(S3RequestFilters.completeMultipartUpload()).size())
                .as(() -> "a multipart upload of " + payload.size()
                        + " bytes should be completed exactly once").isEqualTo(1);
        assertPartsCover(payload, latestAttemptPerPart(server));
        server.clearExchanges();
    }

    public static void assertMultipartOpenedNotCompleted(S3Server server, int size) {
        awaitQuiescence(server);
        assertMultipartOpened(server, size);
        assertThat(server.requestsMatching(S3RequestFilters.completeMultipartUpload()))
                .as(() -> "an upload that could not finish must not be completed (size " + size + ")").isEmpty();
        server.clearExchanges();
    }

    public static void assertSimplePut(S3Server server, Payload payload, int attempts) {
        awaitQuiescence(server);
        int size = payload.size();
        assertThat(server.requestsMatching(S3RequestFilters.createMultipartUpload())).as(() -> "a simple PutObject of " + size
                        + " bytes must not open a CreateMultipartUpload").isEmpty();

        List<CapturedRequest> puts = server.requestsMatching(S3RequestFilters.simplePut());
        assertThat(puts.size()).as(() -> "expected " + attempts + " simple PUT attempt(s) for " + size
                        + " bytes, saw " + puts.size()).isEqualTo(attempts);
        for (CapturedRequest put : puts) {
            assertThat(put.fullBodyLength()).as("each PUT attempt must carry the full payload").isEqualTo(size);
            assertThat(put.fullBodyDigest()).as("each PUT attempt body must equal the payload").isEqualTo(payload.sha256());
        }
        server.clearExchanges();
    }

    public static void assertPartsCover(Payload payload, List<CapturedRequest> parts) {
        int offset = 0;
        for (CapturedRequest part : parts) {
            int len = Math.toIntExact(part.fullBodyLength());
            int partOffset = offset;
            assertThat(part.fullBodyDigest()).as(() -> "part at offset " + partOffset + " (len " + len
                            + ") bytes must equal the payload's byte range").isEqualTo(payload.sha256(partOffset, len));
            offset += len;
        }
        assertThat(offset).as("the parts must together cover the whole payload").isEqualTo(payload.size());
    }

    public static void assertPartsAtSize(Payload payload, List<CapturedRequest> parts, int partSize) {
        int size = payload.size();
        int expectedParts = (size + partSize - 1) / partSize;
        assertThat(parts.size()).as(() -> "a " + size + "-byte payload at a " + partSize + "-byte part size should be "
                        + expectedParts + " parts, saw " + parts.size() + ": " + partLengths(parts)).isEqualTo(expectedParts);
        for (int i = 0; i < parts.size(); i++) {
            long expected = Math.min((long) partSize, size - (long) i * partSize);
            int at = i;
            assertThat(parts.get(i).fullBodyLength()).as(() -> "part " + (at + 1) + " of " + size + " bytes should be " + expected
                            + " bytes on a " + partSize + " grid, saw " + partLengths(parts)).isEqualTo(expected);
        }
    }

    private static List<Long> partLengths(List<CapturedRequest> parts) {
        return parts.stream().map(CapturedRequest::fullBodyLength).collect(Collectors.toList());
    }

    public static List<CapturedRequest> latestAttemptPerPart(S3Server server) {
        Map<Integer, CapturedRequest> byPart = new LinkedHashMap<>();
        for (CapturedRequest part : server.requestsMatching(S3RequestFilters.uploadPart())) {
            byPart.put(Integer.parseInt(part.queryParameter("partNumber")), part);
        }
        List<CapturedRequest> parts = new ArrayList<>(byPart.values());
        parts.sort(Comparator.comparingInt(r -> Integer.parseInt(r.queryParameter("partNumber"))));
        return parts;
    }

    private static void assertMultipartOpened(S3Server server, int size) {
        assertThat(server.requestsMatching(S3RequestFilters.createMultipartUpload()).size())
                .as(() -> "size " + size + " should open exactly one CreateMultipartUpload, saw "
                        + server.requestsMatching(S3RequestFilters.createMultipartUpload()).size()).isEqualTo(1);
        assertThat(server.requestsMatching(S3RequestFilters.simplePut()))
                .as(() -> "a multipart upload must not also send a simple PutObject (size " + size + ")").isEmpty();
    }
}
