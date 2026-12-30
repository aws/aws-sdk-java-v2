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

package software.amazon.awssdk.http.crt;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.http.crt.CrtHttpClientTestUtils.createRequest;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.ResponseTimingHttpRequest;
import software.amazon.awssdk.http.SdkHttpClient;

class AwsCrtHttpClientResponseTimingTest {

    @RegisterExtension
    static final WireMockExtension MOCK_SERVER = WireMockExtension.newInstance()
                                                                    .options(wireMockConfig().dynamicPort())
                                                                    .build();

    @ParameterizedTest
    @ValueSource(ints = {200, 204})
    void call_whenMainResponseHeadersArrive_invokesCallbackBeforeReturning(int statusCode,
                                                                           WireMockRuntimeInfo wireMock) throws Exception {
        Instant expectedResponseTime = Instant.parse("2026-01-02T03:04:05Z");
        AtomicReference<Instant> responseHeadersReceivedTime = new AtomicReference<>();
        boolean hasBody = statusCode == 200;
        ResponseDefinitionBuilder responseDefinition = aResponse().withStatus(statusCode);
        if (hasBody) {
            responseDefinition.withBody("response");
        }
        MOCK_SERVER.stubFor(any(urlPathEqualTo("/")).willReturn(responseDefinition));
        URI endpoint = URI.create("http://localhost:" + wireMock.getHttpPort());

        try (SdkHttpClient client = AwsCrtHttpClient.create()) {
            HttpExecuteRequest request =
                HttpExecuteRequest.builder()
                                  .request(createRequest(endpoint))
                                  .contentStreamProvider(() -> new ByteArrayInputStream(new byte[0]))
                                  .build();
            ResponseTimingHttpRequest executableRequest = (ResponseTimingHttpRequest) client.prepareRequest(request);
            executableRequest.responseHeadersReceivedCallback(() -> responseHeadersReceivedTime.set(expectedResponseTime));
            assertThat(responseHeadersReceivedTime).hasNullValue();

            HttpExecuteResponse response = executableRequest.call();
            try {
                assertThat(responseHeadersReceivedTime).hasValue(expectedResponseTime);
                assertThat(response.httpResponse().statusCode()).isEqualTo(statusCode);
                assertThat(response.responseBody().isPresent()).isEqualTo(hasBody);
            } finally {
                if (response.responseBody().isPresent()) {
                    response.responseBody().get().close();
                }
            }
        }
    }
}
