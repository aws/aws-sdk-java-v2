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

package software.amazon.awssdk.http.auth.aws.internal.signer.util;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
import software.amazon.awssdk.identity.spi.AwsSessionCredentialsIdentity;

class CredentialUtilsTest {

    @Test
    void sanitizeCredentials_withNothingToTrim_returnsSameCredentials() {
        AwsCredentialsIdentity credentials = AwsCredentialsIdentity.create("akid", "skid");

        assertThat(CredentialUtils.sanitizeCredentials(credentials)).isSameAs(credentials);
    }

    @Test
    void sanitizeCredentials_withSessionCredentialsAndNothingToTrim_returnsSameCredentials() {
        AwsSessionCredentialsIdentity credentials = AwsSessionCredentialsIdentity.create("akid", "skid", "token");

        assertThat(CredentialUtils.sanitizeCredentials(credentials)).isSameAs(credentials);
    }

    @Test
    void sanitizeCredentials_withWhitespace_returnsTrimmedCredentials() {
        AwsCredentialsIdentity sanitized = CredentialUtils.sanitizeCredentials(AwsCredentialsIdentity.create(" akid ", "skid\t"));

        assertThat(sanitized.accessKeyId()).isEqualTo("akid");
        assertThat(sanitized.secretAccessKey()).isEqualTo("skid");
    }

    @Test
    void sanitizeCredentials_withWhitespaceInSessionToken_returnsTrimmedSessionCredentials() {
        AwsCredentialsIdentity sanitized =
            CredentialUtils.sanitizeCredentials(AwsSessionCredentialsIdentity.create("akid", "skid", " token\n"));

        assertThat(sanitized).isInstanceOf(AwsSessionCredentialsIdentity.class);
        assertThat(((AwsSessionCredentialsIdentity) sanitized).sessionToken()).isEqualTo("token");
        assertThat(sanitized.accessKeyId()).isEqualTo("akid");
    }
}
