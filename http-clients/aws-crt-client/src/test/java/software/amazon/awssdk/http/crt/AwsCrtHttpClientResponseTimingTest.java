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
import static software.amazon.awssdk.http.internal.SdkInternalHttpExecutionAttribute.RESPONSE_HEADERS_RECEIVED_CALLBACK;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import software.amazon.awssdk.http.ExecutableHttpRequest;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.SdkHttpClient;

class AwsCrtHttpClientResponseTimingTest {

    @RegisterExtension
    static final WireMockExtension MOCK_SERVER = WireMockExtension.newInstance()
                                                                    .options(wireMockConfig().dynamicPort())
                                                                    .build();

    @Test
    void call_whenMainResponseHeadersArrive_invokesCallback(WireMockRuntimeInfo wireMock) throws Exception {
        Instant expectedResponseTime = Instant.parse("2026-01-02T03:04:05Z");
        AtomicReference<Instant> responseHeadersReceivedTime = new AtomicReference<>();
        MOCK_SERVER.stubFor(any(urlPathEqualTo("/"))
                                .willReturn(aResponse().withStatus(200).withBody("response")));
        URI endpoint = URI.create("http://localhost:" + wireMock.getHttpPort());

        try (SdkHttpClient client = AwsCrtHttpClient.create()) {
            HttpExecuteRequest request =
                HttpExecuteRequest.builder()
                                  .request(createRequest(endpoint))
                                  .contentStreamProvider(() -> new ByteArrayInputStream(new byte[0]))
                                  .putHttpExecutionAttribute(
                                      RESPONSE_HEADERS_RECEIVED_CALLBACK,
                                      () -> responseHeadersReceivedTime.set(expectedResponseTime))
                                  .build();
            ExecutableHttpRequest executableRequest = client.prepareRequest(request);
            assertThat(responseHeadersReceivedTime).hasNullValue();

            HttpExecuteResponse response = executableRequest.call();
            try {
                assertThat(response.httpResponse().statusCode()).isEqualTo(200);
                assertThat(responseHeadersReceivedTime).hasValue(expectedResponseTime);
            } finally {
                if (response.responseBody().isPresent()) {
                    response.responseBody().get().close();
                }
            }
        }
    }
}
