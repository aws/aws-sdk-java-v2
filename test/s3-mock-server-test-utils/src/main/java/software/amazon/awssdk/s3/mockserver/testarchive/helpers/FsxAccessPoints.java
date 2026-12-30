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

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.server.helpers.fsx.FsxForbiddenHeaderList;
import software.amazon.awssdk.s3.mockserver.server.helpers.fsx.FsxMockServer;
import software.amazon.awssdk.s3.mockserver.server.helpers.fsx.FsxProfile;
import software.amazon.awssdk.s3.mockserver.testarchive.ResolvedTarget;
import software.amazon.awssdk.s3.mockserver.testarchive.S3Target;

public final class FsxAccessPoints {

    private FsxAccessPoints() {
    }

    public static FsxProfile profile(S3Target.Kind kind) {
        switch (kind) {
            case FSX_ONTAP:
                return FsxProfile.ONTAP;
            case FSX_OPENZFS:
                return FsxProfile.OPENZFS;
            default:
                throw new IllegalArgumentException("a target of kind " + kind + " is not an FSx access point");
        }
    }

    public static FsxMockServer through(S3Server server, ResolvedTarget target, FsxProfile.Deployment deployment) {
        return FsxMockServer.of(server, profile(target.target().kind()), target.accessPoint(), deployment);
    }

    public static void assertMultipartAnswersNameTheAlias(S3Server server, ResolvedTarget target, String key) {
        String bucketElement = "<Bucket>" + target.accessPoint().alias() + "</Bucket>";
        String create = answer(server, S3RequestFilters.createMultipartUpload(), "CreateMultipartUpload");
        assertThat(create).as(() -> "the Initiate answer names " + bucketElement + ": " + create)
                .contains(bucketElement);
        String complete = answer(server, S3RequestFilters.completeMultipartUpload(), "CompleteMultipartUpload");
        assertThat(complete).as(() -> "the Complete answer names " + bucketElement + ": " + complete)
                .contains(bucketElement);
        String location = "<Location>https://" + target.accessPoint().alias() + ".s3." + target.accessPoint().region()
                + ".amazonaws.com/" + key + "</Location>";
        assertThat(complete).as(() -> "the Complete answer carries " + location + ": " + complete).contains(location);
    }

    public static List<String> forbiddenHeadersTheSdkSent(S3Server server, ResolvedTarget target,
                                                          FsxProfile.Deployment deployment,
                                                          String... headersTheRowSets) {
        return FsxForbiddenHeaderList.violations(server.requests(), profile(target.target().kind()), deployment,
                Arrays.asList(headersTheRowSets));
    }

    public static void assertSdkSentNoForbiddenHeader(S3Server server, ResolvedTarget target,
                                                      FsxProfile.Deployment deployment, String... headersTheRowSets) {
        List<String> sent = forbiddenHeadersTheSdkSent(server, target, deployment, headersTheRowSets);
        assertThat(sent).as(() -> "the headers the SDK added that " + target.target().kind() + " in " + deployment
                + " refuses").isEmpty();
    }

    private static String answer(S3Server server, Predicate<CapturedRequest> filter, String operation) {
        List<CapturedExchange> exchanges = server.exchangesMatching(filter);
        assertThat(exchanges).as(() -> "exactly one answered " + operation + ": " + server.requests()).hasSize(1);
        return new String(exchanges.get(0).response().body(), StandardCharsets.UTF_8);
    }
}
