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
import java.util.Objects;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.server.helpers.AccessPoint;
import software.amazon.awssdk.s3.mockserver.testarchive.ResolvedTarget;
import software.amazon.awssdk.s3.mockserver.testarchive.S3Target;

public final class AccessPointRequests {

    private static final Pattern CREDENTIAL_SCOPE =
            Pattern.compile("Credential=[^/,\\s]+/\\d{8}/([^/,\\s]+)/([^/,\\s]+)/aws4_request");

    private AccessPointRequests() {
    }

    public static String host(ResolvedTarget target, Region clientRegion) {
        AccessPoint accessPoint = target.accessPoint();
        if (target.target().addressing() == S3Target.Addressing.ARN) {
            return accessPoint.name() + "-" + accessPoint.accountId() + ".s3-accesspoint." + accessPoint.region()
                    + ".amazonaws.com";
        }
        return accessPoint.alias() + ".s3." + clientRegion.id() + ".amazonaws.com";
    }

    public static String signingRegion(ResolvedTarget target, Region clientRegion) {
        return target.target().addressing() == S3Target.Addressing.ARN
                ? target.accessPoint().region()
                : clientRegion.id();
    }

    public static void assertAddressed(CapturedRequest request, ResolvedTarget target, Region clientRegion) {
        String host = host(target, clientRegion);
        assertThat(request.header("Host")).as(() -> "Host header of " + describe(request)).isEqualTo(host);
        assertThat(request.connectHost()).as(() -> "host dialed for " + describe(request)).isEqualTo(host);
        String authorization = request.header("Authorization");
        assertThat(authorization).as(() -> "a SigV4 credential scope on " + describe(request))
                .containsPattern(CREDENTIAL_SCOPE);
        Matcher scope = CREDENTIAL_SCOPE.matcher(authorization);
        assertThat(scope.find()).as("the credential scope just matched").isTrue();
        assertThat(scope.group(1))
                .as(() -> "signing region of " + describe(request) + ": " + authorization)
                .isEqualTo(signingRegion(target, clientRegion));
        assertThat(scope.group(2))
                .as(() -> "signing name of " + describe(request) + ": " + authorization)
                .isEqualTo("s3");
    }

    public static void assertEveryRequestAddressed(S3Server server, ResolvedTarget target, Region clientRegion,
                                                   String key) {
        List<CapturedRequest> requests = server.requests();
        assertThat(requests).as("no request was captured").isNotEmpty();
        for (CapturedRequest request : requests) {
            assertAddressed(request, target, clientRegion);
            if (!S3RequestFilters.listObjectsV2().test(request)) {
                assertThat(pathOf(request)).as(() -> "path of " + describe(request)).isEqualTo("/" + key);
            }
        }
    }

    public static void assertMultipartAnswersNameTheFrontedBucket(S3Server server, ResolvedTarget target,
                                                                   Region clientRegion, String key) {
        String bucketElement = "<Bucket>" + target.accessPoint().bucket() + "</Bucket>";
        String create = answer(server, S3RequestFilters.createMultipartUpload(), "CreateMultipartUpload");
        assertThat(create)
                .as(() -> "the Initiate answer names " + bucketElement + ": " + create)
                .contains(bucketElement);
        String complete = answer(server, S3RequestFilters.completeMultipartUpload(), "CompleteMultipartUpload");
        assertThat(complete)
                .as(() -> "the Complete answer names " + bucketElement + ": " + complete)
                .contains(bucketElement);
        String location = "<Location>https://" + host(target, clientRegion) + "/" + formEncoded(key)
                + "</Location>";
        assertThat(complete).as(() -> "the Complete answer carries " + location + ": " + complete).contains(location);
    }

    public static void assertListingsNameTheFrontedBucket(S3Server server, ResolvedTarget target) {
        String nameElement = "<Name>" + target.accessPoint().bucket() + "</Name>";
        List<CapturedExchange> lists = server.exchangesMatching(S3RequestFilters.listObjectsV2());
        assertThat(lists).as("no ListObjectsV2 was answered").isNotEmpty();
        for (CapturedExchange list : lists) {
            String body = new String(list.response().body(), StandardCharsets.UTF_8);
            assertThat(body).as(() -> "the listing names " + nameElement + ": " + body).contains(nameElement);
        }
    }

    private static String answer(S3Server server, Predicate<CapturedRequest> filter, String operation) {
        List<CapturedExchange> exchanges = server.exchangesMatching(filter);
        assertThat(exchanges).as(() -> "exactly one answered " + operation + ": " + server.requests()).hasSize(1);
        return new String(exchanges.get(0).response().body(), StandardCharsets.UTF_8);
    }

    private static String pathOf(CapturedRequest request) {
        String path = Objects.requireNonNull(request.path(), "path");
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
