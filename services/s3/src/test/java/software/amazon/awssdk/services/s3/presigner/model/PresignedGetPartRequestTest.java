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

package software.amazon.awssdk.services.s3.presigner.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import nl.jqno.equalsverifier.EqualsVerifier;
import nl.jqno.equalsverifier.Warning;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;

class PresignedGetPartRequestTest {
    private static final Map<String, List<String>> SIGNED_HEADERS;
    private static final SdkBytes SIGNED_PAYLOAD = SdkBytes.fromUtf8String("fake-payload");

    static {
        Map<String, List<String>> map = new HashMap<>();
        map.put("host", Collections.singletonList("localhost"));
        SIGNED_HEADERS = Collections.unmodifiableMap(map);
    }

    private static SdkHttpRequest httpRequest() {
        return SdkHttpFullRequest.builder()
                                 .uri(URI.create("https://localhost"))
                                 .method(SdkHttpMethod.GET)
                                 .build();
    }

    private static PresignedGetPartRequest maximal() {
        return PresignedGetPartRequest.builder()
                                      .expiration(Instant.MAX)
                                      .httpRequest(httpRequest())
                                      .signedHeaders(SIGNED_HEADERS)
                                      .signedPayload(SIGNED_PAYLOAD)
                                      .isBrowserExecutable(false)
                                      .build();
    }

    private static PresignedGetPartRequest minimal() {
        return PresignedGetPartRequest.builder()
                                      .expiration(Instant.MAX)
                                      .httpRequest(httpRequest())
                                      .signedHeaders(SIGNED_HEADERS)
                                      .isBrowserExecutable(false)
                                      .build();
    }

    @Test
    void equalsAndHashCode_shouldFollowContract() {
        EqualsVerifier.forClass(PresignedGetPartRequest.class)
                      .withPrefabValues(SdkHttpRequest.class,
                                        SdkHttpFullRequest.builder().uri(URI.create("https://a.com")).method(SdkHttpMethod.GET)
                                                          .build(),
                                        SdkHttpFullRequest.builder().uri(URI.create("https://b.com")).method(SdkHttpMethod.GET)
                                                          .build())
                      .withPrefabValues(SdkBytes.class, SdkBytes.fromUtf8String("a"), SdkBytes.fromUtf8String("b"))
                      .suppress(Warning.STRICT_INHERITANCE, Warning.ALL_FIELDS_SHOULD_BE_USED, Warning.NULL_FIELDS)
                      .verify();
    }

    @Test
    void build_withAllProperties_setsFields() {
        PresignedGetPartRequest request = maximal();

        assertThat(request.expiration()).isEqualTo(Instant.MAX);
        assertThat(request.signedHeaders()).isEqualTo(SIGNED_HEADERS);
        assertThat(request.signedPayload()).contains(SIGNED_PAYLOAD);
        assertThat(request.url().toString()).isEqualTo("https://localhost");
    }

    @Test
    void build_withMinimalProperties_hasNoSignedPayload() {
        PresignedGetPartRequest request = minimal();

        assertThat(request.expiration()).isEqualTo(Instant.MAX);
        assertThat(request.signedHeaders()).isEqualTo(SIGNED_HEADERS);
        assertThat(request.signedPayload()).isEmpty();
    }

    @Test
    void build_withoutExpiration_throwsNullPointerException() {
        assertThatThrownBy(() -> minimal().toBuilder().expiration(null).build())
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("expiration");
    }

    @Test
    void build_withoutHttpRequest_throwsNullPointerException() {
        assertThatThrownBy(() -> minimal().toBuilder().httpRequest(null).build())
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("httpRequest");
    }

    @Test
    void signedPayload_whenAbsent_isEmpty() {
        assertThat(minimal().signedPayload()).isNotPresent();
    }

    @Test
    void signedPayload_whenPresent_returnsValue() {
        assertThat(maximal().signedPayload()).isPresent();
    }
}
