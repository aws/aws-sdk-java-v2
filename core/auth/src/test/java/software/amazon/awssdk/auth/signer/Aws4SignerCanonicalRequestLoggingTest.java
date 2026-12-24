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

package software.amazon.awssdk.auth.signer;

import static java.time.ZoneOffset.UTC;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.signer.params.Aws4PresignerParams;
import software.amazon.awssdk.auth.signer.params.Aws4SignerParams;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.testutils.LogCaptor;
import software.amazon.awssdk.utils.BinaryUtils;

/**
 * Checks that the canonical request {@link Aws4Signer} logs at DEBUG holds only allowlisted query and header values.
 */
public class Aws4SignerCanonicalRequestLoggingTest {
    private static final String ACCESS_KEY_ID = "AKIDLOGTESTACCESSKEY";
    private static final String SECRET_KEY = "SECRETLOGTESTKEYdonotlog";
    private static final String SESSION_TOKEN = "SESSIONTOKENLOGTESTdonotlog";
    private static final String SECRET_HEADER_VALUE = "SECRETHEADERVALUEdonotlog";
    private static final String SECRET_QUERY_VALUE = "SECRETQUERYVALUEdonotlog";
    private static final String HOST = "demo.us-east-1.amazonaws.com";
    private static final String CANONICAL_REQUEST_PREFIX = "AWS4 Canonical Request: ";
    private static final String STRING_TO_SIGN_PREFIX = "AWS4 String to sign: ";
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(351153000968L), UTC);
    private static final String PAYLOAD = "abc";
    private static final String AMZ_DATE = "19810216T063000Z";

    private final Aws4Signer signer = Aws4Signer.create();

    @Test
    public void sign_withSessionCredentials_logsOnlyAllowlistedValues() {
        Supplier<String> sign = () -> signer.sign(request().build(), signerParams())
                                            .firstMatchingHeader("Authorization").get();

        String signatureWithoutDebug = sign.get();
        List<String> messages;
        String signatureWithDebug;
        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            signatureWithDebug = sign.get();
            messages = messages(logCaptor);
        }

        assertThat(signatureWithDebug).isEqualTo(signatureWithoutDebug);
        assertNoSecrets(messages);
        assertThat(canonicalRequestMessage(messages))
            .isEqualTo(CANONICAL_REQUEST_PREFIX + "POST\n"
                       + "/path/to/object\n"
                       + "secret-param=*****\n"
                       + "host:" + HOST + "\n"
                       + "x-amz-date:" + AMZ_DATE + "\n"
                       + "x-amz-security-token:*****\n"
                       + "x-secret-header:*****\n"
                       + "\n"
                       + "host;x-amz-date;x-amz-security-token;x-secret-header\n"
                       + payloadHash());
    }

    @Test
    public void presign_withSessionCredentials_logsOnlyAllowlistedValues() {
        Supplier<String> presign = () -> signer.presign(request().build(), presignerParams())
                                               .firstMatchingRawQueryParameter("X-Amz-Signature").get();

        String signatureWithoutDebug = presign.get();
        List<String> messages;
        String signatureWithDebug;
        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            signatureWithDebug = presign.get();
            messages = messages(logCaptor);
        }

        assertThat(signatureWithDebug).isEqualTo(signatureWithoutDebug);
        assertNoSecrets(messages);
        assertThat(canonicalRequestMessage(messages))
            .isEqualTo(CANONICAL_REQUEST_PREFIX + "POST\n"
                       + "/path/to/object\n"
                       + "X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Credential=*****&X-Amz-Date=" + AMZ_DATE
                       + "&X-Amz-Expires=300&X-Amz-Security-Token=*****&X-Amz-SignedHeaders=host%3Bx-secret-header"
                       + "&secret-param=*****\n"
                       + "host:" + HOST + "\n"
                       + "x-secret-header:*****\n"
                       + "\n"
                       + "host;x-secret-header\n"
                       + payloadHash());
    }

    @Test
    public void sign_withEdgeCaseQueryAndHeaders_logsRedactedLayout() {
        SdkHttpFullRequest.Builder request =
            SdkHttpFullRequest.builder()
                              .method(SdkHttpMethod.GET)
                              .uri(URI.create("https://" + HOST))
                              .encodedPath("/")
                              .putHeader("Host", HOST)
                              .putHeader("X-Multi", Arrays.asList("one", "two"))
                              .putRawQueryParameter("multi", Arrays.asList("b", "a"))
                              .putRawQueryParameter("empty", "")
                              .putRawQueryParameter("nullValue", (String) null)
                              .putRawQueryParameter("", "ignored");

        String canonicalRequest = signAndCaptureCanonicalRequest(request, basicParams());

        assertThat(canonicalRequest)
            .isEqualTo(CANONICAL_REQUEST_PREFIX + "GET\n"
                       + "/\n"
                       + "empty=*****&multi=*****&multi=*****&nullValue=*****\n"
                       + "host:" + HOST + "\n"
                       + "x-amz-date:" + AMZ_DATE + "\n"
                       + "x-multi:*****\n"
                       + "\n"
                       + "host;x-amz-date;x-multi\n"
                       + BinaryUtils.toHex(sha256("")));
    }

    @Test
    public void sign_withNoQueryParameters_logsEmptyQueryLine() {
        SdkHttpFullRequest.Builder request =
            SdkHttpFullRequest.builder()
                              .method(SdkHttpMethod.GET)
                              .uri(URI.create("https://" + HOST))
                              .encodedPath("/")
                              .putHeader("Host", HOST);

        String canonicalRequest = signAndCaptureCanonicalRequest(request, basicParams());

        assertThat(canonicalRequest)
            .isEqualTo(CANONICAL_REQUEST_PREFIX + "GET\n"
                       + "/\n"
                       + "\n"
                       + "host:" + HOST + "\n"
                       + "x-amz-date:" + AMZ_DATE + "\n"
                       + "\n"
                       + "host;x-amz-date\n"
                       + BinaryUtils.toHex(sha256("")));
    }

    @Test
    public void sign_withHarmlessLookingNamesOutsideAllowlist_redactsTheirValues() {
        SdkHttpFullRequest.Builder request =
            SdkHttpFullRequest.builder()
                              .method(SdkHttpMethod.GET)
                              .uri(URI.create("https://" + HOST))
                              .encodedPath("/")
                              .putHeader("Host", HOST)
                              .putHeader("Content-Language", "en-US")
                              .putHeader("X-Amz-Date-Copy", AMZ_DATE)
                              .putRawQueryParameter("x-amz-expires", "300")
                              .putRawQueryParameter("X-Amz-Date-Copy", AMZ_DATE);

        String canonicalRequest = signAndCaptureCanonicalRequest(request, basicParams());

        assertThat(canonicalRequest)
            .isEqualTo(CANONICAL_REQUEST_PREFIX + "GET\n"
                       + "/\n"
                       + "X-Amz-Date-Copy=*****&x-amz-expires=*****\n"
                       + "content-language:*****\n"
                       + "host:" + HOST + "\n"
                       + "x-amz-date:" + AMZ_DATE + "\n"
                       + "x-amz-date-copy:*****\n"
                       + "\n"
                       + "content-language;host;x-amz-date;x-amz-date-copy\n"
                       + BinaryUtils.toHex(sha256("")));
    }

    @Test
    public void sign_withControlCharacterInLoggedHeader_escapesLoggedValue() {
        // The signer sets the host header from the endpoint, so a caller-set x-amz-content-sha256 carries the character.
        SdkHttpFullRequest.Builder request =
            SdkHttpFullRequest.builder()
                              .method(SdkHttpMethod.GET)
                              .uri(URI.create("https://" + HOST))
                              .encodedPath("/")
                              .putHeader("Host", HOST)
                              .putHeader("x-amz-content-sha256", "abc\u001bdef");

        String canonicalRequest = signAndCaptureCanonicalRequest(request, basicParams());

        assertThat(canonicalRequest)
            .isEqualTo(CANONICAL_REQUEST_PREFIX + "GET\n"
                       + "/\n"
                       + "\n"
                       + "host:" + HOST + "\n"
                       + "x-amz-content-sha256:abc\\u001bdef\n"
                       + "x-amz-date:" + AMZ_DATE + "\n"
                       + "\n"
                       + "host;x-amz-content-sha256;x-amz-date\n"
                       + BinaryUtils.toHex(sha256("")));
    }

    @Test
    public void sign_withOnlyAllowlistedNames_logsTheSignedCanonicalRequest() {
        SdkHttpFullRequest.Builder request =
            SdkHttpFullRequest.builder()
                              .method(SdkHttpMethod.GET)
                              .uri(URI.create("https://" + HOST + ":5432"))
                              .encodedPath("/")
                              .putHeader("Host", HOST + ":5432")
                              .putHeader("x-amz-content-sha256", "UNSIGNED-PAYLOAD")
                              .putHeader("Content-Type", "text/plain")
                              .putHeader("Content-Length", "3")
                              .putHeader("Content-Encoding", "gzip")
                              .putHeader("x-amz-decoded-content-length", "3")
                              .putRawQueryParameter("X-Amz-Algorithm", "AWS4-HMAC-SHA256")
                              .putRawQueryParameter("X-Amz-Date", AMZ_DATE)
                              .putRawQueryParameter("X-Amz-Expires", "300")
                              .putRawQueryParameter("X-Amz-SignedHeaders", "host;x-amz-date");

        List<String> messages;
        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            signer.sign(request.build(), basicParams());
            messages = messages(logCaptor);
        }

        String loggedCanonicalRequest = canonicalRequestMessage(messages).substring(CANONICAL_REQUEST_PREFIX.length());
        assertThat(loggedCanonicalRequest).contains("content-encoding:gzip\n",
                                                   "content-length:3\n",
                                                   "content-type:text/plain\n",
                                                   "host:" + HOST + ":5432\n",
                                                   "x-amz-decoded-content-length:3\n")
                                         .doesNotContain("*****");
        assertThat(BinaryUtils.toHex(sha256(loggedCanonicalRequest))).isEqualTo(signedCanonicalRequestHash(messages));
    }

    private String signAndCaptureCanonicalRequest(SdkHttpFullRequest.Builder request, Aws4SignerParams params) {
        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            signer.sign(request.build(), params);
            return canonicalRequestMessage(messages(logCaptor));
        }
    }

    private static SdkHttpFullRequest.Builder request() {
        return SdkHttpFullRequest.builder()
                                 .contentStreamProvider(() -> new ByteArrayInputStream(PAYLOAD.getBytes(StandardCharsets.UTF_8)))
                                 .method(SdkHttpMethod.POST)
                                 .uri(URI.create("https://" + HOST))
                                 .encodedPath("/path/to/object")
                                 .putHeader("Host", HOST)
                                 .putHeader("x-secret-header", SECRET_HEADER_VALUE)
                                 .putRawQueryParameter("secret-param", SECRET_QUERY_VALUE);
    }

    private static Aws4SignerParams basicParams() {
        return Aws4SignerParams.builder()
                               .awsCredentials(AwsBasicCredentials.create(ACCESS_KEY_ID, SECRET_KEY))
                               .signingName("demo")
                               .signingRegion(Region.US_EAST_1)
                               .signingClockOverride(CLOCK)
                               .build();
    }

    private static Aws4SignerParams signerParams() {
        return Aws4SignerParams.builder()
                               .awsCredentials(AwsSessionCredentials.create(ACCESS_KEY_ID, SECRET_KEY, SESSION_TOKEN))
                               .signingName("demo")
                               .signingRegion(Region.US_EAST_1)
                               .signingClockOverride(CLOCK)
                               .build();
    }

    private static Aws4PresignerParams presignerParams() {
        return Aws4PresignerParams.builder()
                                  .awsCredentials(AwsSessionCredentials.create(ACCESS_KEY_ID, SECRET_KEY, SESSION_TOKEN))
                                  .signingName("demo")
                                  .signingRegion(Region.US_EAST_1)
                                  .signingClockOverride(CLOCK)
                                  .expirationTime(CLOCK.instant().plusSeconds(300))
                                  .build();
    }

    private static String payloadHash() {
        return BinaryUtils.toHex(sha256(PAYLOAD));
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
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
