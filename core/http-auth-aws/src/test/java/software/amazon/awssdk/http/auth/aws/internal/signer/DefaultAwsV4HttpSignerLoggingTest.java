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

package software.amazon.awssdk.http.auth.aws.internal.signer;

import static java.time.ZoneOffset.UTC;
import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.http.auth.aws.TestUtils.generateBasicRequest;
import static software.amazon.awssdk.http.auth.aws.TestUtils.testPayload;
import static software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner.AUTH_LOCATION;
import static software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner.EXPIRATION_DURATION;
import static software.amazon.awssdk.http.auth.spi.signer.HttpSigner.SIGNING_CLOCK;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.auth.aws.internal.signer.util.SignerUtils;
import software.amazon.awssdk.http.auth.aws.signer.AwsV4FamilyHttpSigner.AuthLocation;
import software.amazon.awssdk.http.auth.spi.signer.SignRequest;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
import software.amazon.awssdk.identity.spi.AwsSessionCredentialsIdentity;
import software.amazon.awssdk.testutils.LogCaptor;
import software.amazon.awssdk.utils.BinaryUtils;

/**
 * Checks that the canonical request logged at DEBUG holds only allowlisted query and header values.
 */
public class DefaultAwsV4HttpSignerLoggingTest {
    private static final String ACCESS_KEY_ID = "AKIDLOGTESTACCESSKEY";
    private static final String SECRET_KEY = "SECRETLOGTESTKEYdonotlog";
    private static final String SESSION_TOKEN = "SESSIONTOKENLOGTESTdonotlog";
    private static final String SECRET_HEADER_VALUE = "SECRETHEADERVALUEdonotlog";
    private static final String SECRET_QUERY_VALUE = "SECRETQUERYVALUEdonotlog";
    private static final String HOST = "demo.us-east-1.amazonaws.com";
    private static final String AMZ_DATE = "19810216T063000Z";
    private static final String CANONICAL_REQUEST_PREFIX = "AWS4 Canonical Request: ";
    private static final String STRING_TO_SIGN_PREFIX = "AWS4 String to sign: ";
    private static final String PAYLOAD_HASH = BinaryUtils.toHex(SignerUtils.hash(testPayload()));

    private final DefaultAwsV4HttpSigner signer = new DefaultAwsV4HttpSigner();

    @Test
    void sign_withSessionCredentials_logsOnlyAllowlistedValues() {
        SignRequest<AwsSessionCredentialsIdentity> request = request(signRequest -> { });

        String signatureWithoutDebug = authorization(signer.sign(request).request());
        List<String> messages;
        String signatureWithDebug;
        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            signatureWithDebug = authorization(signer.sign(request).request());
            messages = messages(logCaptor);
        }

        assertThat(signatureWithDebug).isEqualTo(signatureWithoutDebug);
        assertNoSecrets(messages);
        assertThat(canonicalRequestMessage(messages))
            .isEqualTo(CANONICAL_REQUEST_PREFIX + "POST\n"
                       + "/path/to/object\n"
                       + "secret-param=*****\n"
                       + "host:" + HOST + "\n"
                       + "x-amz-archive-description:*****\n"
                       + "x-amz-content-sha256:" + PAYLOAD_HASH + "\n"
                       + "x-amz-date:" + AMZ_DATE + "\n"
                       + "x-amz-security-token:*****\n"
                       + "x-secret-header:*****\n"
                       + "\n"
                       + "host;x-amz-archive-description;x-amz-content-sha256;x-amz-date;x-amz-security-token;x-secret-header\n"
                       + PAYLOAD_HASH);
    }

    @Test
    void presign_withSessionCredentials_logsOnlyAllowlistedValues() {
        SignRequest<AwsSessionCredentialsIdentity> request =
            request(signRequest -> signRequest.putProperty(AUTH_LOCATION, AuthLocation.QUERY_STRING)
                                              .putProperty(EXPIRATION_DURATION, Duration.ofMinutes(5)));

        String signatureWithoutDebug = signer.sign(request).request().firstMatchingRawQueryParameter("X-Amz-Signature").get();
        List<String> messages;
        String signatureWithDebug;
        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            signatureWithDebug = signer.sign(request).request().firstMatchingRawQueryParameter("X-Amz-Signature").get();
            messages = messages(logCaptor);
        }

        assertThat(signatureWithDebug).isEqualTo(signatureWithoutDebug);
        assertNoSecrets(messages);
        assertThat(canonicalRequestMessage(messages))
            .isEqualTo(CANONICAL_REQUEST_PREFIX + "POST\n"
                       + "/path/to/object\n"
                       + "X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Credential=*****&X-Amz-Date=" + AMZ_DATE
                       + "&X-Amz-Expires=300&X-Amz-Security-Token=*****"
                       + "&X-Amz-SignedHeaders=host%3Bx-amz-archive-description%3Bx-secret-header&secret-param=*****\n"
                       + "host:" + HOST + "\n"
                       + "x-amz-archive-description:*****\n"
                       + "x-secret-header:*****\n"
                       + "\n"
                       + "host;x-amz-archive-description;x-secret-header\n"
                       + PAYLOAD_HASH);
    }

    @Test
    void sign_withMultiValueAndEmptyQueryParameters_logsRedactedLayout() {
        String canonicalRequest = signAndCaptureCanonicalRequest(
            httpRequest -> httpRequest.removeHeader("x-amz-archive-description")
                                      .putHeader("X-Multi", Arrays.asList("one", "two"))
                                      .putRawQueryParameter("multi", Arrays.asList("b", "a"))
                                      .putRawQueryParameter("empty", "")
                                      .putRawQueryParameter("nullValue", (String) null)
                                      .putRawQueryParameter("", "ignored"));

        assertThat(canonicalRequest)
            .isEqualTo(CANONICAL_REQUEST_PREFIX + "POST\n"
                       + "/\n"
                       + "empty=*****&multi=*****&multi=*****&nullValue=*****\n"
                       + "host:" + HOST + "\n"
                       + "x-amz-content-sha256:" + PAYLOAD_HASH + "\n"
                       + "x-amz-date:" + AMZ_DATE + "\n"
                       + "x-multi:*****\n"
                       + "\n"
                       + "host;x-amz-content-sha256;x-amz-date;x-multi\n"
                       + PAYLOAD_HASH);
    }

    @Test
    void sign_withNoQueryParameters_logsEmptyQueryLine() {
        String canonicalRequest = signAndCaptureCanonicalRequest(
            httpRequest -> httpRequest.removeHeader("x-amz-archive-description"));

        assertThat(canonicalRequest)
            .isEqualTo(CANONICAL_REQUEST_PREFIX + "POST\n"
                       + "/\n"
                       + "\n"
                       + "host:" + HOST + "\n"
                       + "x-amz-content-sha256:" + PAYLOAD_HASH + "\n"
                       + "x-amz-date:" + AMZ_DATE + "\n"
                       + "\n"
                       + "host;x-amz-content-sha256;x-amz-date\n"
                       + PAYLOAD_HASH);
    }

    @Test
    void sign_withHarmlessLookingNamesOutsideAllowlist_redactsTheirValues() {
        String canonicalRequest = signAndCaptureCanonicalRequest(
            httpRequest -> httpRequest.removeHeader("x-amz-archive-description")
                                      .putHeader("Content-Language", "en-US")
                                      .putHeader("X-Amz-Date-Copy", AMZ_DATE)
                                      .putRawQueryParameter("x-amz-expires", "300")
                                      .putRawQueryParameter("X-Amz-Date-Copy", AMZ_DATE));

        assertThat(canonicalRequest)
            .isEqualTo(CANONICAL_REQUEST_PREFIX + "POST\n"
                       + "/\n"
                       + "X-Amz-Date-Copy=*****&x-amz-expires=*****\n"
                       + "content-language:*****\n"
                       + "host:" + HOST + "\n"
                       + "x-amz-content-sha256:" + PAYLOAD_HASH + "\n"
                       + "x-amz-date:" + AMZ_DATE + "\n"
                       + "x-amz-date-copy:*****\n"
                       + "\n"
                       + "content-language;host;x-amz-content-sha256;x-amz-date;x-amz-date-copy\n"
                       + PAYLOAD_HASH);
    }

    @Test
    void sign_withControlCharacterInHost_escapesLoggedHost() {
        String canonicalRequest = signAndCaptureCanonicalRequest(
            httpRequest -> httpRequest.removeHeader("x-amz-archive-description")
                                      .putHeader("Host", HOST + "\u001b:3306"));

        assertThat(canonicalRequest)
            .isEqualTo(CANONICAL_REQUEST_PREFIX + "POST\n"
                       + "/\n"
                       + "\n"
                       + "host:" + HOST + "\\u001b:3306\n"
                       + "x-amz-content-sha256:" + PAYLOAD_HASH + "\n"
                       + "x-amz-date:" + AMZ_DATE + "\n"
                       + "\n"
                       + "host;x-amz-content-sha256;x-amz-date\n"
                       + PAYLOAD_HASH);
    }

    @Test
    void sign_withOnlyAllowlistedNames_logsTheSignedCanonicalRequest() {
        SignRequest<AwsCredentialsIdentity> request = generateBasicRequest(
            AwsCredentialsIdentity.create(ACCESS_KEY_ID, SECRET_KEY),
            httpRequest -> httpRequest.removeHeader("x-amz-archive-description")
                                      .putHeader("Host", HOST + ":5432")
                                      .putHeader("Content-Type", "text/plain")
                                      .putHeader("Content-Length", "3")
                                      .putHeader("Content-Encoding", "gzip")
                                      .putHeader("x-amz-decoded-content-length", "3")
                                      .putRawQueryParameter("X-Amz-Algorithm", "AWS4-HMAC-SHA256")
                                      .putRawQueryParameter("X-Amz-Date", AMZ_DATE)
                                      .putRawQueryParameter("X-Amz-Expires", "300")
                                      .putRawQueryParameter("X-Amz-SignedHeaders", "host;x-amz-date"),
            signRequest -> signRequest.putProperty(SIGNING_CLOCK, Clock.fixed(Instant.ofEpochMilli(351153000968L), UTC)));

        List<String> messages;
        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            signer.sign(request);
            messages = messages(logCaptor);
        }

        String loggedCanonicalRequest = canonicalRequestMessage(messages).substring(CANONICAL_REQUEST_PREFIX.length());
        assertThat(loggedCanonicalRequest).contains("content-encoding:gzip\n",
                                                   "content-length:3\n",
                                                   "content-type:text/plain\n",
                                                   "host:" + HOST + ":5432\n",
                                                   "x-amz-decoded-content-length:3\n")
                                         .doesNotContain("*****");
        assertThat(BinaryUtils.toHex(SignerUtils.hash(loggedCanonicalRequest))).isEqualTo(signedCanonicalRequestHash(messages));
    }

    private String signAndCaptureCanonicalRequest(Consumer<SdkHttpRequest.Builder> requestOverrides) {
        SignRequest<AwsCredentialsIdentity> request = generateBasicRequest(
            AwsCredentialsIdentity.create(ACCESS_KEY_ID, SECRET_KEY),
            requestOverrides,
            signRequest -> signRequest.putProperty(SIGNING_CLOCK, Clock.fixed(Instant.ofEpochMilli(351153000968L), UTC)));
        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            signer.sign(request);
            return canonicalRequestMessage(messages(logCaptor));
        }
    }

    private static SignRequest<AwsSessionCredentialsIdentity> request(
        Consumer<SignRequest.Builder<AwsSessionCredentialsIdentity>> overrides) {
        return generateBasicRequest(
            AwsSessionCredentialsIdentity.create(ACCESS_KEY_ID, SECRET_KEY, SESSION_TOKEN),
            httpRequest -> httpRequest.encodedPath("/path/to/object")
                                      .putHeader("x-secret-header", SECRET_HEADER_VALUE)
                                      .putRawQueryParameter("secret-param", SECRET_QUERY_VALUE),
            signRequest -> {
                signRequest.putProperty(SIGNING_CLOCK, Clock.fixed(Instant.ofEpochMilli(351153000968L), UTC));
                overrides.accept(signRequest);
            });
    }

    private static String authorization(SdkHttpRequest request) {
        return request.firstMatchingHeader("Authorization").get();
    }

    private static List<String> messages(LogCaptor logCaptor) {
        return logCaptor.loggedEvents().stream()
                        .map(e -> e.getMessage().getFormattedMessage())
                        .collect(Collectors.toList());
    }

    private static String canonicalRequestMessage(List<String> messages) {
        List<String> canonical = messages.stream()
                                         .filter(m -> m.startsWith(CANONICAL_REQUEST_PREFIX))
                                         .collect(Collectors.toList());
        assertThat(canonical).hasSize(1);
        return canonical.get(0);
    }

    /**
     * Returns the hash of the signed canonical request, which is the last line of the logged string to sign.
     */
    private static String signedCanonicalRequestHash(List<String> messages) {
        List<String> stringsToSign = messages.stream()
                                             .filter(m -> m.startsWith(STRING_TO_SIGN_PREFIX))
                                             .collect(Collectors.toList());
        assertThat(stringsToSign).hasSize(1);
        String stringToSign = stringsToSign.get(0);
        return stringToSign.substring(stringToSign.lastIndexOf('\n') + 1);
    }

    private static void assertNoSecrets(List<String> messages) {
        assertThat(messages).isNotEmpty();
        for (String message : messages) {
            assertThat(message).doesNotContain(ACCESS_KEY_ID)
                               .doesNotContain(SECRET_KEY)
                               .doesNotContain(SESSION_TOKEN)
                               .doesNotContain(SECRET_HEADER_VALUE)
                               .doesNotContain(SECRET_QUERY_VALUE);
        }
    }
}
