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

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.server.helpers.MultiRegionAccessPoint;
import software.amazon.awssdk.s3.mockserver.server.helpers.sigv4a.SigV4aVerifier;
import software.amazon.awssdk.s3.mockserver.testarchive.ResolvedTarget;

public final class MultiRegionRequests {

    private static final Pattern SIGV4A_SCOPE =
            Pattern.compile("^" + SigV4aVerifier.ALGORITHM + " Credential=[^/,\\s]+/\\d{8}/([^/,\\s]+)/aws4_request,");

    private static final Pattern SIGV4_SCOPE =
            Pattern.compile("^AWS4-HMAC-SHA256 Credential=[^/,\\s]+/\\d{8}/([^/,\\s]+)/([^/,\\s]+)/aws4_request,");

    private MultiRegionRequests() {
    }

    public static void assertSignedWithSigV4a(CapturedRequest request, ResolvedTarget target) {
        String host = target.multiRegionAccessPoint().host();
        assertThat(request.header("Host")).as(() -> "Host header of " + describe(request)).isEqualTo(host);
        assertThat(request.connectHost()).as(() -> "host dialed for " + describe(request)).isEqualTo(host);
        String authorization = request.header("Authorization");
        Matcher scope = SIGV4A_SCOPE.matcher(authorization == null ? "" : authorization);
        if (!scope.find()) {
            assertThat(authorization).as(() -> "a SigV4A credential scope on " + describe(request))
                    .containsPattern(SIGV4A_SCOPE);
        }
        assertThat(scope.group(1)).as(() -> "signing name of " + describe(request)).isEqualTo("s3");
        assertThat(request.header(SigV4aVerifier.REGION_SET_HEADER))
                .as(() -> "region set of " + describe(request)).isEqualTo("*");
    }

    public static void assertEveryRequestSignedWithSigV4a(S3Server server, ResolvedTarget target, String key) {
        List<CapturedRequest> requests = server.requests();
        assertThat(requests).as("no request was captured").isNotEmpty();
        for (CapturedRequest request : requests) {
            assertSignedWithSigV4a(request, target);
            assertThat(pathOf(request)).as(() -> "path of " + describe(request)).isEqualTo("/" + key);
        }
    }

    public static void assertSignedWithSigV4(CapturedRequest request, ResolvedTarget target, Region region) {
        String host = target.multiRegionAccessPoint().host();
        assertThat(request.header("Host")).as(() -> "Host header of " + describe(request)).isEqualTo(host);
        assertThat(request.connectHost()).as(() -> "host dialed for " + describe(request)).isEqualTo(host);
        String authorization = request.header("Authorization");
        Matcher scope = SIGV4_SCOPE.matcher(authorization == null ? "" : authorization);
        if (!scope.find()) {
            assertThat(authorization).as(() -> "a SigV4 credential scope on " + describe(request))
                    .containsPattern(SIGV4_SCOPE);
        }
        assertThat(scope.group(1)).as(() -> "signing region of " + describe(request)).isEqualTo(region.id());
        assertThat(scope.group(2)).as(() -> "signing name of " + describe(request)).isEqualTo("s3");
        assertThat(request.headers().get(SigV4aVerifier.REGION_SET_HEADER))
                .as(() -> "region set of " + describe(request)).isNull();
    }

    public static void assertEveryRequestSignedWithSigV4(S3Server server, ResolvedTarget target, Region region,
                                                         String key) {
        List<CapturedRequest> requests = server.requests();
        assertThat(requests).as("no request was captured").isNotEmpty();
        for (CapturedRequest request : requests) {
            assertSignedWithSigV4(request, target, region);
            assertThat(pathOf(request)).as(() -> "path of " + describe(request)).isEqualTo("/" + key);
        }
    }

    public static void assertMultipartAnswersNameTheRoutedBucket(S3Server server, ResolvedTarget target,
                                                                 String routedBucket, String key) {
        String bucketElement = "<Bucket>" + routedBucket + "</Bucket>";
        String create = answer(server, S3RequestFilters.createMultipartUpload(), "CreateMultipartUpload");
        assertThat(create).as(() -> "the Initiate answer names " + bucketElement + ": " + create)
                .contains(bucketElement);
        String complete = answer(server, S3RequestFilters.completeMultipartUpload(), "CompleteMultipartUpload");
        assertThat(complete).as(() -> "the Complete answer names " + bucketElement + ": " + complete)
                .contains(bucketElement);
        MultiRegionAccessPoint mrap = target.multiRegionAccessPoint();
        String location = "<Location>https://" + mrap.host() + "/" + formEncoded(key) + "</Location>";
        assertThat(complete).as(() -> "the Complete answer carries " + location + ": " + complete).contains(location);
    }

    private static String answer(S3Server server, Predicate<CapturedRequest> filter, String operation) {
        List<CapturedExchange> exchanges = server.exchangesMatching(filter);
        assertThat(exchanges).as(() -> "exactly one answered " + operation + ": " + server.requests()).hasSize(1);
        return new String(exchanges.get(0).response().body(), StandardCharsets.UTF_8);
    }

    private static String pathOf(CapturedRequest request) {
        String path = request.path();
        int q = path.indexOf('?');
        return q < 0 ? path : path.substring(0, q);
    }

    private static String describe(CapturedRequest request) {
        return request.method() + " " + request.path() + " " + request.queryParameters().keySet();
    }

    private static String formEncoded(String key) {
        try {
            return URLEncoder.encode(key, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
