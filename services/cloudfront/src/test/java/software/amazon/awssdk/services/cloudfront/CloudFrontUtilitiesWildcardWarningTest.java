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

package software.amazon.awssdk.services.cloudfront;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.cloudfront.model.CannedSignerRequest;
import software.amazon.awssdk.services.cloudfront.model.CustomSignerRequest;
import software.amazon.awssdk.testutils.LogCaptor;

class CloudFrontUtilitiesWildcardWarningTest {
    private static final String RESOURCE_URL = "https://d1234.cloudfront.net/images/photo.jpg";
    private static final String WILDCARD_RESOURCE_URL = "https://d1234.cloudfront.net/images/*";
    private static final Instant EXPIRATION = Instant.parse("2030-01-01T00:00:00Z");

    private static PrivateKey privateKey;

    private final CloudFrontUtilities cloudFrontUtilities = CloudFrontUtilities.create();
    private LogCaptor logCaptor;

    @BeforeAll
    static void generateKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        privateKey = generator.generateKeyPair().getPrivate();
    }

    @BeforeEach
    void setUp() {
        CloudFrontUtilities.resetWildcardResourceUrlWarning();
        logCaptor = LogCaptor.create(Level.WARN);
    }

    @AfterEach
    void tearDown() {
        logCaptor.close();
        CloudFrontUtilities.resetWildcardResourceUrlWarning();
    }

    @Test
    void getSignedUrlWithCustomPolicy_whenResourceUrlHasWildcardAndNoPattern_logsWarning() {
        cloudFrontUtilities.getSignedUrlWithCustomPolicy(customRequest(WILDCARD_RESOURCE_URL, null));

        assertThat(wildcardWarnings()).hasSize(1);
        assertThat(wildcardWarnings().get(0).getMessage().getFormattedMessage())
            .contains("contains '*' and no resourceUrlPattern is set")
            .contains("CustomSignerRequest.Builder#resourceUrlPattern")
            .doesNotContain(WILDCARD_RESOURCE_URL);
    }

    @Test
    void getCookiesForCustomPolicy_whenResourceUrlHasWildcardAndNoPattern_logsWarning() {
        cloudFrontUtilities.getCookiesForCustomPolicy(customRequest(WILDCARD_RESOURCE_URL, null));

        assertThat(wildcardWarnings()).hasSize(1);
    }

    @Test
    void customPolicy_whenResourceUrlHasWildcardRepeatedly_logsWarningOnce() {
        cloudFrontUtilities.getSignedUrlWithCustomPolicy(customRequest(WILDCARD_RESOURCE_URL, null));
        cloudFrontUtilities.getSignedUrlWithCustomPolicy(customRequest(WILDCARD_RESOURCE_URL, null));
        cloudFrontUtilities.getCookiesForCustomPolicy(customRequest(WILDCARD_RESOURCE_URL, null));

        assertThat(wildcardWarnings()).hasSize(1);
    }

    @Test
    void customPolicy_whenWarnIsDisabledOnFirstWildcardCall_logsWarningAfterWarnIsEnabled() {
        logCaptor.close();
        try (LogCaptor errorOnlyCaptor = LogCaptor.create(Level.ERROR)) {
            cloudFrontUtilities.getSignedUrlWithCustomPolicy(customRequest(WILDCARD_RESOURCE_URL, null));
            assertThat(errorOnlyCaptor.loggedEvents()).isEmpty();
        }
        logCaptor = LogCaptor.create(Level.WARN);

        cloudFrontUtilities.getSignedUrlWithCustomPolicy(customRequest(WILDCARD_RESOURCE_URL, null));

        assertThat(wildcardWarnings()).hasSize(1);
    }

    @Test
    void customPolicy_whenPatternIsSet_doesNotLogWarning() {
        cloudFrontUtilities.getSignedUrlWithCustomPolicy(customRequest(RESOURCE_URL, WILDCARD_RESOURCE_URL));
        cloudFrontUtilities.getCookiesForCustomPolicy(customRequest(RESOURCE_URL, WILDCARD_RESOURCE_URL));
        cloudFrontUtilities.getSignedUrlWithCustomPolicy(customRequest(WILDCARD_RESOURCE_URL, WILDCARD_RESOURCE_URL));

        assertThat(wildcardWarnings()).isEmpty();
    }

    @Test
    void customPolicy_whenResourceUrlHasNoWildcard_doesNotLogWarning() {
        cloudFrontUtilities.getSignedUrlWithCustomPolicy(customRequest(RESOURCE_URL, null));
        cloudFrontUtilities.getCookiesForCustomPolicy(customRequest(RESOURCE_URL, null));

        assertThat(wildcardWarnings()).isEmpty();
    }

    @Test
    void cannedPolicy_whenResourceUrlHasWildcard_doesNotLogWarning() {
        CannedSignerRequest request = CannedSignerRequest.builder()
                                                         .resourceUrl(WILDCARD_RESOURCE_URL)
                                                         .privateKey(privateKey)
                                                         .keyPairId("keyPairId")
                                                         .expirationDate(EXPIRATION)
                                                         .build();

        cloudFrontUtilities.getSignedUrlWithCannedPolicy(request);
        cloudFrontUtilities.getCookiesForCannedPolicy(request);

        assertThat(wildcardWarnings()).isEmpty();
    }

    private List<LogEvent> wildcardWarnings() {
        return logCaptor.loggedEvents().stream()
                        .filter(event -> event.getLevel() == Level.WARN)
                        .filter(event -> event.getMessage().getFormattedMessage().contains("resourceUrlPattern"))
                        .collect(Collectors.toList());
    }

    private static CustomSignerRequest customRequest(String resourceUrl, String resourceUrlPattern) {
        return CustomSignerRequest.builder()
                                  .resourceUrl(resourceUrl)
                                  .resourceUrlPattern(resourceUrlPattern)
                                  .privateKey(privateKey)
                                  .keyPairId("keyPairId")
                                  .expirationDate(EXPIRATION)
                                  .build();
    }
}
