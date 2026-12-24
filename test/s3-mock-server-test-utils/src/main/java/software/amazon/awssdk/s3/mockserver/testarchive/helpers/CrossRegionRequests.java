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

package software.amazon.awssdk.s3.mockserver.testarchive.helpers;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.s3.mockserver.client.feature.BooleanFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.services.s3.model.S3Exception;

public final class CrossRegionRequests {

    private static final Pattern CREDENTIAL_SCOPE =
            Pattern.compile("Credential=[^/,\\s]+/\\d{8}/([^/,\\s]+)/([^/,\\s]+)/aws4_request");
    private static final long QUIESCENCE_IDLE_MILLIS = 500;
    private static final long QUIESCENCE_TIMEOUT_MILLIS = 15_000;

    private CrossRegionRequests() {
    }

    public static String regionalHost(String bucket, Region region) {
        return bucket + ".s3." + region.id() + ".amazonaws.com";
    }

    public static boolean addressesGlobalEndpoint(Region clientRegion, BooleanFeature.State crossRegion) {
        return Region.US_EAST_1.equals(clientRegion) && crossRegion != BooleanFeature.State.TRUE;
    }

    public static String firstHost(String bucket, Region clientRegion, BooleanFeature.State crossRegion) {
        return addressesGlobalEndpoint(clientRegion, crossRegion)
                ? bucket + ".s3.amazonaws.com"
                : regionalHost(bucket, clientRegion);
    }

    public static int refusalStatus(Region clientRegion, BooleanFeature.State crossRegion) {
        return addressesGlobalEndpoint(clientRegion, crossRegion) ? 307 : 301;
    }

    public static S3Exception assertRefusal(Throwable thrown, Region clientRegion, BooleanFeature.State crossRegion) {
        Throwable cause = thrown;
        while (cause != null && !(cause instanceof S3Exception)) {
            cause = cause.getCause();
        }
        assertThat(cause).as(() -> "an S3Exception in the chain of " + thrown).isNotNull();
        S3Exception refusal = (S3Exception) cause;
        assertThat(refusal.statusCode()).as(() -> "the status of " + refusal)
                .isEqualTo(refusalStatus(clientRegion, crossRegion));
        return refusal;
    }

    public static void assertRefusedOnce(S3Server server, String bucket, Region clientRegion,
                                         BooleanFeature.State crossRegion) {
        server.awaitQuiescence(QUIESCENCE_IDLE_MILLIS, QUIESCENCE_TIMEOUT_MILLIS);
        List<CapturedExchange> exchanges = server.exchanges();
        assertThat(exchanges).as("one request, refused").hasSize(1);
        assertFirst(exchanges.get(0), bucket, clientRegion, crossRegion);
    }

    public static int assertRefusedOnceThenSentToBucketRegion(S3Server server, String bucket, Region clientRegion,
                                                              Region bucketRegion, BooleanFeature.State crossRegion) {
        server.awaitQuiescence(QUIESCENCE_IDLE_MILLIS, QUIESCENCE_TIMEOUT_MILLIS);
        List<CapturedExchange> exchanges = server.exchanges();
        assertThat(exchanges.size()).as(() -> "the refused request and at least its re-send: " + describe(exchanges))
                .isGreaterThanOrEqualTo(2);
        CapturedExchange first = exchanges.get(0);
        assertFirst(first, bucket, clientRegion, crossRegion);
        assertThat(identity(exchanges.get(1).request())).as(() -> "the second request re-sends the first: "
                + describe(exchanges)).isEqualTo(identity(first.request()));
        String host = regionalHost(bucket, bucketRegion);
        Set<String> sent = new HashSet<>();
        for (CapturedExchange exchange : exchanges.subList(1, exchanges.size())) {
            CapturedRequest request = exchange.request();
            assertAddressed(request, host, bucketRegion);
            assertThat(exchange.response()).as(() -> "an answer to " + describe(request)).isNotNull();
            assertThat(exchange.response().statusCode()).as(() -> "the status of " + describe(request))
                    .isBetween(200, 299);
            assertThat(sent).as(() -> describe(request) + " is sent once: " + describe(exchanges))
                    .doesNotContain(identity(request));
            sent.add(identity(request));
        }
        return exchanges.size();
    }

    private static void assertFirst(CapturedExchange first, String bucket, Region clientRegion,
                                    BooleanFeature.State crossRegion) {
        assertAddressed(first.request(), firstHost(bucket, clientRegion, crossRegion), clientRegion);
        assertThat(first.response()).as(() -> "an answer to " + describe(first.request())).isNotNull();
        assertThat(first.response().statusCode()).as(() -> "the status of " + describe(first.request()))
                .isEqualTo(refusalStatus(clientRegion, crossRegion));
    }

    private static void assertAddressed(CapturedRequest request, String host, Region signingRegion) {
        assertThat(request.header("Host")).as(() -> "Host header of " + describe(request)).isEqualTo(host);
        assertThat(request.connectHost()).as(() -> "host dialed for " + describe(request)).isEqualTo(host);
        String authorization = request.header("Authorization");
        assertThat(authorization).as(() -> "a SigV4 credential scope on " + describe(request))
                .containsPattern(CREDENTIAL_SCOPE);
        Matcher scope = CREDENTIAL_SCOPE.matcher(authorization);
        assertThat(scope.find() ? scope.group(1) : null)
                .as(() -> "signing region of " + describe(request) + ": " + authorization)
                .isEqualTo(signingRegion.id());
    }

    private static String identity(CapturedRequest request) {
        List<String> range = request.headers().get("Range");
        return request.method() + " " + request.path() + " " + new TreeMap<>(request.queryParameters())
                + (range == null ? "" : " " + range);
    }

    private static String describe(CapturedRequest request) {
        return identity(request) + " to " + request.header("Host");
    }

    private static String describe(List<CapturedExchange> exchanges) {
        StringBuilder text = new StringBuilder();
        for (CapturedExchange exchange : exchanges) {
            text.append("\n  ").append(describe(exchange.request())).append(" -> ")
                    .append(exchange.response() == null ? "no answer" : exchange.response().statusCode());
        }
        return text.toString();
    }
}
