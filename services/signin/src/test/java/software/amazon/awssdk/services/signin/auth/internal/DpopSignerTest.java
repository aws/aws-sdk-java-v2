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

package software.amazon.awssdk.services.signin.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static software.amazon.awssdk.services.signin.auth.internal.DpopTestUtils.DPOP_IDENTITY;
import static software.amazon.awssdk.services.signin.auth.internal.DpopTestUtils.getJwtPayloadFromEncodedDpopHeader;
import static software.amazon.awssdk.services.signin.auth.internal.DpopTestUtils.verifySignature;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.auth.spi.signer.AsyncSignRequest;
import software.amazon.awssdk.http.auth.spi.signer.AsyncSignedRequest;
import software.amazon.awssdk.http.auth.spi.signer.HttpSigner;
import software.amazon.awssdk.http.auth.spi.signer.SignRequest;
import software.amazon.awssdk.http.auth.spi.signer.SignedRequest;
import software.amazon.awssdk.services.signin.internal.DpopIdentity;
import software.amazon.awssdk.services.signin.internal.DpopSigner;

public class DpopSignerTest {
    private static final Instant SIGNING_INSTANT = Instant.parse("2026-01-02T03:04:05Z");
    private static final Clock SIGNING_CLOCK = Clock.fixed(SIGNING_INSTANT, ZoneOffset.UTC);

    @Test
    void sign_withoutSigningClock_usesSystemTime() throws Exception {
        DpopSigner signer = new DpopSigner();
        SdkHttpRequest httpRequest = SdkHttpRequest.builder()
                                                  .uri("https://test-endpoint.com/path")
                                                  .method(SdkHttpMethod.GET)
                                                  .build();
        SignRequest<DpopIdentity> request = SignRequest.builder(DPOP_IDENTITY).request(httpRequest).build();

        long beforeSigning = Instant.now().getEpochSecond();
        SignedRequest signed = signer.sign(request);
        long afterSigning = Instant.now().getEpochSecond();

        String dpopHeader = signed.request().headers().get("DPoP").get(0);
        Map<String, Object> payload = getJwtPayloadFromEncodedDpopHeader(dpopHeader);
        assertThat(((Number) payload.get("iat")).longValue()).isBetween(beforeSigning, afterSigning);
    }

    @Test
    public void sign_addsDpopHeaderWithValidSignature() throws Exception {
        DpopSigner signer = new DpopSigner();
        SignedRequest signed = signer.sign(
            SignRequest.builder(DPOP_IDENTITY)
                       .request(SdkHttpRequest
                                    .builder()
                                    .uri("https://test-endpoint.com:123/path/is/included?query=not&included=false")
                                    .method(SdkHttpMethod.PUT)
                                    .build()
                       )
                       .putProperty(HttpSigner.SIGNING_CLOCK, SIGNING_CLOCK)
                       .build()
        );
        assertNotNull(signed.request().headers().get("DPoP"));
        assertEquals(1, signed.request().headers().get("DPOP").size());
        String dpopHeader = signed.request().headers().get("DPOP").get(0);
        verifySignature(dpopHeader);

        Map<String, Object> payload = getJwtPayloadFromEncodedDpopHeader(dpopHeader);
        assertEquals("PUT", payload.get("htm"));
        assertEquals("https://test-endpoint.com:123/path/is/included", payload.get("htu"));
        assertEquals(SIGNING_INSTANT.getEpochSecond(), ((Number) payload.get("iat")).longValue());
    }

    @Test
    public void signAsync_addsDpopHeaderWithValidSignature() throws Exception {
        DpopSigner signer = new DpopSigner();
        AsyncSignedRequest signed = signer.signAsync(
            AsyncSignRequest.builder(DPOP_IDENTITY)
                            .request(SdkHttpRequest
                                    .builder()
                                    .uri("https://test-endpoint.com:123/path/is/included?query=not&included=false")
                                    .method(SdkHttpMethod.PUT)
                                    .build()
                       )
                            .putProperty(HttpSigner.SIGNING_CLOCK, SIGNING_CLOCK)
                            .build()
        ).join();

        assertNotNull(signed.request().headers().get("DPoP"));
        assertEquals(1, signed.request().headers().get("DPOP").size());
        String dpopHeader = signed.request().headers().get("DPOP").get(0);
        verifySignature(dpopHeader);

        Map<String, Object> payload = getJwtPayloadFromEncodedDpopHeader(dpopHeader);
        assertEquals("PUT", payload.get("htm"));
        assertEquals("https://test-endpoint.com:123/path/is/included", payload.get("htu"));
        assertEquals(SIGNING_INSTANT.getEpochSecond(), ((Number) payload.get("iat")).longValue());
    }
}
