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

package software.amazon.awssdk.services.iam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.SdkSystemSetting;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.services.iam.RequestCapturingInterceptor.RequestCapturedException;
import software.amazon.awssdk.services.iam.model.GetUserRequest;

class IamClientCreateTest {
    private final Map<String, String> previousProperties = new HashMap<>();

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        String missingProfileFile = tempDir.resolve("missing").toString();
        setProperty("aws.configFile", missingProfileFile);
        setProperty("aws.sharedCredentialsFile", missingProfileFile);
        setProperty(SdkSystemSetting.AWS_IGNORE_CONFIGURED_ENDPOINT_URLS.property(), "true");
        setProperty(SdkSystemSetting.AWS_USE_FIPS_ENDPOINT.property(), "false");
        setProperty(SdkSystemSetting.AWS_USE_DUALSTACK_ENDPOINT.property(), "false");
        setProperty(SdkSystemSetting.AWS_ACCESS_KEY_ID.property(), "akid");
        setProperty(SdkSystemSetting.AWS_SECRET_ACCESS_KEY.property(), "skid");
        RequestCapturingInterceptor.enable();
    }

    @AfterEach
    void tearDown() {
        RequestCapturingInterceptor.disable();
        previousProperties.forEach((key, value) -> {
            if (value == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, value);
            }
        });
    }

    static Stream<Arguments> regionsAndEndpoints() {
        return Stream.of(
            Arguments.of("us-east-1", "iam.amazonaws.com", "us-east-1"),
            Arguments.of("us-west-2", "iam.amazonaws.com", "us-east-1"),
            Arguments.of("eu-west-1", "iam.amazonaws.com", "us-east-1"),
            Arguments.of("aws-global", "iam.amazonaws.com", "us-east-1"),
            Arguments.of("xx-unknown-1", "iam.amazonaws.com", "us-east-1"),
            Arguments.of("cn-north-1", "iam.cn-north-1.amazonaws.com.cn", "cn-north-1"),
            Arguments.of("cn-northwest-1", "iam.cn-north-1.amazonaws.com.cn", "cn-north-1"),
            Arguments.of("us-gov-east-1", "iam.us-gov.amazonaws.com", "us-gov-west-1"),
            Arguments.of("us-iso-west-1", "iam.us-iso-east-1.c2s.ic.gov", "us-iso-east-1"));
    }

    @ParameterizedTest
    @MethodSource("regionsAndEndpoints")
    void create_withRegionFromSystemProperty_sendsToPartitionEndpoint(String region, String host, String signingRegion) {
        setProperty(SdkSystemSetting.AWS_REGION.property(), region);

        try (IamClient client = IamClient.create()) {
            assertThatThrownBy(() -> client.getUser(GetUserRequest.builder().build()))
                .isInstanceOf(RequestCapturedException.class);
        }

        assertSentTo(host, signingRegion);
    }

    @ParameterizedTest
    @MethodSource("regionsAndEndpoints")
    void asyncCreate_withRegionFromSystemProperty_sendsToPartitionEndpoint(String region, String host, String signingRegion) {
        setProperty(SdkSystemSetting.AWS_REGION.property(), region);

        try (IamAsyncClient client = IamAsyncClient.create()) {
            assertThatThrownBy(() -> client.getUser(GetUserRequest.builder().build()).join())
                .hasRootCauseInstanceOf(RequestCapturedException.class);
        }

        assertSentTo(host, signingRegion);
    }

    private void setProperty(String key, String value) {
        if (!previousProperties.containsKey(key)) {
            previousProperties.put(key, System.getProperty(key));
        }
        System.setProperty(key, value);
    }

    private static void assertSentTo(String host, String signingRegion) {
        SdkHttpRequest request = RequestCapturingInterceptor.capturedRequest();
        assertThat(request.host()).isEqualTo(host);
        assertThat(request.firstMatchingHeader("Authorization"))
            .hasValueSatisfying(auth -> assertThat(auth).contains("/" + signingRegion + "/iam/aws4_request"));
    }
}
