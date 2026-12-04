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

import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.http.auth.aws.internal.signer.util.ChecksumUtil.checksummer;
import static software.amazon.awssdk.http.auth.aws.internal.signer.util.CredentialUtils.sanitizeCredentials;
import static software.amazon.awssdk.http.auth.aws.signer.AwsV4FamilyHttpSigner.CHECKSUM_ALGORITHM;
import static software.amazon.awssdk.http.auth.aws.signer.AwsV4FamilyHttpSigner.DOUBLE_URL_ENCODE;
import static software.amazon.awssdk.http.auth.aws.signer.AwsV4FamilyHttpSigner.NORMALIZE_PATH;
import static software.amazon.awssdk.http.auth.aws.signer.AwsV4FamilyHttpSigner.PAYLOAD_SIGNING_ENABLED;
import static software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner.REGION_NAME;
import static software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner.SERVICE_SIGNING_NAME;
import static software.amazon.awssdk.http.auth.spi.signer.HttpSigner.SIGNING_CLOCK;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.checksums.DefaultChecksumAlgorithm;
import software.amazon.awssdk.checksums.spi.ChecksumAlgorithm;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.auth.spi.signer.SignRequest;
import software.amazon.awssdk.http.auth.spi.signer.SignedRequest;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
import software.amazon.awssdk.identity.spi.AwsSessionCredentialsIdentity;

/**
 * Plain header signing runs as one direct sequence in {@link DefaultAwsV4HttpSigner}. These cases check that it produces
 * exactly the request the composed checksummer, header request signer, and payload signer produce.
 */
class DirectHeaderSigningTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-23T12:34:56.789Z"), ZoneOffset.UTC);

    private static Stream<Arguments> requests() {
        List<AwsCredentialsIdentity> credentials = Arrays.asList(
            AwsCredentialsIdentity.create("akid", "skid"),
            AwsCredentialsIdentity.create(" akid ", "skid\t"),
            AwsSessionCredentialsIdentity.create("akid", "skid", "session-token"));
        List<byte[]> payloads = Arrays.asList(null, new byte[0], "{\"TableName\":\"t\"}".getBytes(StandardCharsets.UTF_8),
                                              new byte[10_000]);
        List<Arguments> cases = new ArrayList<>();
        for (AwsCredentialsIdentity identity : credentials) {
            for (byte[] payload : payloads) {
                for (String protocol : new String[] {"https", "http"}) {
                    for (boolean payloadSigning : new boolean[] {true, false}) {
                        cases.add(Arguments.of(identity, payload, protocol, payloadSigning));
                    }
                }
            }
        }
        return cases.stream();
    }

    @ParameterizedTest
    @MethodSource("requests")
    void sign_plainHeaderRequest_matchesComposedSigners(AwsCredentialsIdentity identity, byte[] payload, String protocol,
                                                       boolean payloadSigning) {
        SdkHttpRequest httpRequest = SdkHttpRequest.builder()
                                                   .protocol(protocol)
                                                   .host("dynamodb.us-east-1.amazonaws.com")
                                                   .encodedPath("/foo/./bar")
                                                   .method(SdkHttpMethod.POST)
                                                   .putRawQueryParameter("b", "2")
                                                   .putRawQueryParameter("a", "x y")
                                                   .putHeader("Content-Type", "application/x-amz-json-1.0")
                                                   .putHeader("X-Amz-Target", "DynamoDB_20120810.PutItem")
                                                   .putHeader("X-Spaced", "  one   two ")
                                                   .putHeader("User-Agent", "ignored")
                                                   .build();
        SignRequest.Builder<AwsCredentialsIdentity> builder = SignRequest.builder(identity)
                                                                         .request(httpRequest)
                                                                         .putProperty(REGION_NAME, "us-east-1")
                                                                         .putProperty(SERVICE_SIGNING_NAME, "dynamodb")
                                                                         .putProperty(SIGNING_CLOCK, CLOCK)
                                                                         .putProperty(DOUBLE_URL_ENCODE, true)
                                                                         .putProperty(NORMALIZE_PATH, true)
                                                                         .putProperty(PAYLOAD_SIGNING_ENABLED, payloadSigning);
        ContentStreamProvider provider = payload == null ? null : ContentStreamProvider.fromByteArrayUnsafe(payload);
        if (provider != null) {
            builder.payload(provider);
        }
        SignRequest<AwsCredentialsIdentity> request = builder.build();

        SignedRequest direct = new DefaultAwsV4HttpSigner().sign(request);
        SdkHttpRequest composed = signComposed(request);

        assertThat(direct.request().headers()).isEqualTo(composed.headers());
        assertThat(direct.request().getUri()).isEqualTo(composed.getUri());
        assertThat(direct.payload().orElse(null)).isSameAs(provider);
    }

    /**
     * Expected signatures come from the signer before the direct path existed. The non-ASCII case was also checked
     * against an independent SigV4 implementation.
     */
    private static Stream<Arguments> fixedVectors() {
        return Stream.of(
            Arguments.of("X-Amz-Meta-Name", "caf\u00e9 \u20ac", null,
                         "content-type;host;x-amz-content-sha256;x-amz-date;x-amz-meta-name;x-amz-security-token",
                         "da415e1c3398924b084b50d9437e276601d4cb46c085e0949957ed6bc0218cf7"),
            Arguments.of("x-amz-trailer", "x-amz-checksum-crc32", null,
                         "content-type;host;x-amz-content-sha256;x-amz-date;x-amz-security-token;x-amz-trailer",
                         "febd142d4db23d84b1c49e908f6ed8fd5e56a13ff31ba492c9b05baec89654cd"),
            Arguments.of("x-amz-checksum-crc32", "AAAAAA==", DefaultChecksumAlgorithm.CRC32,
                         "content-type;host;x-amz-checksum-crc32;x-amz-content-sha256;x-amz-date;x-amz-security-token",
                         "e12969a6cc3704b0595bb015d50a165312d18a0d68d2911e32224dff658c192e"));
    }

    @ParameterizedTest
    @MethodSource("fixedVectors")
    void sign_headerRequest_matchesFixedSignature(String headerName, String headerValue, ChecksumAlgorithm checksumAlgorithm,
                                                  String signedHeaders, String signature) {
        SdkHttpRequest httpRequest = SdkHttpRequest.builder()
                                                   .protocol("https")
                                                   .host("dynamodb.us-east-1.amazonaws.com")
                                                   .encodedPath("/")
                                                   .method(SdkHttpMethod.POST)
                                                   .putHeader("Content-Type", "application/x-amz-json-1.0")
                                                   .putHeader(headerName, headerValue)
                                                   .build();
        SignRequest.Builder<AwsCredentialsIdentity> builder =
            SignRequest.builder((AwsCredentialsIdentity) AwsSessionCredentialsIdentity.create("akid", "skid", "session-token"))
                       .request(httpRequest)
                       .payload(ContentStreamProvider.fromUtf8String("{\"TableName\":\"t\"}"))
                       .putProperty(REGION_NAME, "us-east-1")
                       .putProperty(SERVICE_SIGNING_NAME, "dynamodb")
                       .putProperty(SIGNING_CLOCK, CLOCK);
        if (checksumAlgorithm != null) {
            builder.putProperty(CHECKSUM_ALGORITHM, checksumAlgorithm);
        }

        SdkHttpRequest signed = new DefaultAwsV4HttpSigner().sign(builder.build()).request();

        assertThat(signed.firstMatchingHeader("x-amz-content-sha256"))
            .hasValue("f28af92fc15f446717e10364e12f5128ef4611dfaeb8469b0ca93776dd9d3f5a");
        assertThat(signed.firstMatchingHeader("Authorization"))
            .hasValue("AWS4-HMAC-SHA256 Credential=akid/20261123/us-east-1/dynamodb/aws4_request, SignedHeaders="
                      + signedHeaders + ", Signature=" + signature);
    }

    /**
     * Signs the request the way the signer composes components for any other request.
     */
    private static SdkHttpRequest signComposed(SignRequest<AwsCredentialsIdentity> request) {
        V4Properties properties = V4Properties.builder()
                                              .credentials(sanitizeCredentials(request.identity()))
                                              .credentialScope(new CredentialScope("us-east-1", "dynamodb", CLOCK.instant()))
                                              .signingClock(CLOCK)
                                              .doubleUrlEncode(true)
                                              .normalizePath(true)
                                              .build();
        SdkHttpRequest.Builder requestBuilder = request.request().toBuilder();
        ContentStreamProvider payload = request.payload().orElse(null);
        checksummer(request, null, NoOpPayloadChecksumStore.create()).checksum(payload, requestBuilder);
        V4PayloadSigner.create().beforeSigning(requestBuilder, payload);
        return V4RequestSigner.header(properties).sign(requestBuilder).getSignedRequest().build();
    }
}
