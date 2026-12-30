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

package software.amazon.awssdk.http.apache5;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.request;
import static org.assertj.core.api.Assertions.assertThat;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import java.net.URI;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.hc.client5.http.AuthenticationStrategy;
import org.apache.hc.client5.http.auth.AuthSchemeFactory;
import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.ChallengeType;
import org.apache.hc.client5.http.auth.UsernamePasswordCredentials;
import org.apache.hc.client5.http.impl.DefaultAuthenticationStrategy;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.apache.hc.client5.http.impl.auth.BasicSchemeFactory;
import org.apache.hc.core5.http.config.Registry;
import org.apache.hc.core5.http.config.RegistryBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;

public class Apache5HttpClientProxyAuthTest {
    private static final String USERNAME = "testuser";
    private static final String PASSWORD = "testpass";

    // Header value is "Basic " + base64(<username> + ':' + <password>)
    // https://datatracker.ietf.org/doc/html/rfc7617#section-2
    private static final String BASIC_PROXY_AUTH_HEADER =
        "Basic " + Base64.getEncoder().encodeToString((USERNAME + ":" + PASSWORD).getBytes());

    private WireMockServer mockProxy;
    private SdkHttpClient httpClient;

    @BeforeEach
    public void setup() {
        mockProxy = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        mockProxy.start();
    }

    @AfterEach
    public void teardown() {
        if (mockProxy != null) {
            mockProxy.stop();
            mockProxy = null;
        }

        if (httpClient != null) {
            httpClient.close();
            httpClient = null;
        }
    }

    @Test
    public void proxyAuthentication_whenPreemptiveAuthEnabled_shouldSendProxyAuthorizationHeader() throws Exception {
        mockProxy.stubFor(any(anyUrl())
                              .withHeader("Proxy-Authorization", equalTo(BASIC_PROXY_AUTH_HEADER))
                              .willReturn(aResponse()
                                              .withStatus(200)
                                              .withBody("Success")));

        // Create HTTP client with preemptive proxy authentication enabled
        httpClient = Apache5HttpClient.builder()
                                      .proxyConfiguration(ProxyConfiguration.builder()
                                                                            .endpoint(URI.create("http://localhost:" + mockProxy.port()))
                                                                            .username("testuser")
                                                                            .password("testpass")
                                                                            .preemptiveBasicAuthenticationEnabled(true)
                                                                            .build())
                                      .build();

        // Create a request
        SdkHttpRequest request = SdkHttpRequest.builder()
                                               .method(SdkHttpMethod.GET)
                                               .uri(URI.create("http://example.com/test"))
                                               .build();

        HttpExecuteRequest executeRequest = HttpExecuteRequest.builder()
                                                              .request(request)
                                                              .build();

        // Execute the request - should succeed with preemptive auth header
        HttpExecuteResponse response = httpClient.prepareRequest(executeRequest).call();
        assertThat(response.httpResponse().statusCode()).isEqualTo(200);

        mockProxy.verify(1, anyRequestedFor(anyUrl()));
        mockProxy.verify(1, anyRequestedFor(anyUrl())
                      .withHeader("Proxy-Authorization", equalTo(BASIC_PROXY_AUTH_HEADER)));

    }

    @Test
    public void proxyAuthentication_whenPreemptiveAuthDisabled_shouldUseChallengeResponseAuth() throws Exception {
        // First request without auth header should get 407
        mockProxy.stubFor(any(anyUrl())
                              .willReturn(aResponse()
                                              .withStatus(407)
                                              .withHeader("Proxy-Authenticate", "Basic realm=\"proxy\"")));

        // Second request with auth header should succeed
        mockProxy.stubFor(any(anyUrl())
                              .withHeader("Proxy-Authorization", matching(BASIC_PROXY_AUTH_HEADER))
                              .willReturn(aResponse()
                                              .withStatus(200)
                                              .withBody("Success")));

        // Create HTTP client with preemptive proxy authentication disabled
        httpClient = Apache5HttpClient.builder()
                                      .proxyConfiguration(ProxyConfiguration.builder()
                                                                            .endpoint(URI.create("http://localhost:" + mockProxy.port()))
                                                                            .username("testuser")
                                                                            .password("testpass")
                                                                            .preemptiveBasicAuthenticationEnabled(false)
                                                                            .build())
                                      .build();

        // Create a request
        SdkHttpRequest request = SdkHttpRequest.builder()
                                               .method(SdkHttpMethod.GET)
                                               .uri(URI.create("http://example.com/test"))
                                               .build();

        HttpExecuteRequest executeRequest = HttpExecuteRequest.builder()
                                                              .request(request)
                                                              .build();

        // Execute the request - should succeed after challenge-response
        HttpExecuteResponse response = httpClient.prepareRequest(executeRequest).call();
        assertThat(response.httpResponse().statusCode()).isEqualTo(200);

        // Verify challenge-response flow - 2 requests total
        mockProxy.verify(2, anyRequestedFor(anyUrl()));
        mockProxy.verify(1, anyRequestedFor(anyUrl()).withoutHeader("Proxy-Authorization"));
        mockProxy.verify(1, anyRequestedFor(anyUrl())
                      .withHeader("Proxy-Authorization", equalTo(BASIC_PROXY_AUTH_HEADER)));

    }


    @Test
    public void proxyAuthentication_whenCustomStrategyConfigured_shouldAuthenticateConnectRequest() throws Exception {
        AtomicBoolean proxyStrategyCalled = new AtomicBoolean(false);

        // First CONNECT request receives an authentication challenge.
        mockProxy.stubFor(request("CONNECT", anyUrl())
                              .atPriority(2)
                              .willReturn(aResponse()
                                              .withStatus(407)
                                              .withHeader("Proxy-Authenticate", "Basic realm=\"proxy\"")));

        // Retried CONNECT request with proxy authorization succeeds.
        mockProxy.stubFor(request("CONNECT", anyUrl())
                              .withHeader("Proxy-Authorization", equalTo(BASIC_PROXY_AUTH_HEADER))
                              .atPriority(1)
                              .willReturn(aResponse().withStatus(404)));

        Registry<AuthSchemeFactory> authSchemeRegistry =
            RegistryBuilder.<AuthSchemeFactory>create()
                           .register("Basic", BasicSchemeFactory.INSTANCE)
                           .build();

        BasicCredentialsProvider credentialsProvider = new BasicCredentialsProvider();
        credentialsProvider.setCredentials(
            new AuthScope("localhost", mockProxy.port()),
            new UsernamePasswordCredentials(USERNAME, PASSWORD.toCharArray()));

        AuthenticationStrategy proxyAuthenticationStrategy = (challengeType, challenges, context) -> {
            if (challengeType == ChallengeType.PROXY) {
                proxyStrategyCalled.set(true);
            }
            return DefaultAuthenticationStrategy.INSTANCE.select(challengeType, challenges, context);
        };

        httpClient = Apache5HttpClient.builder()
                                      .proxyConfiguration(ProxyConfiguration.builder()
                                                                            .endpoint(URI.create("http://localhost:" + mockProxy.port()))
                                                                            .build())
                                      .credentialsProvider(credentialsProvider)
                                      .authSchemeRegistry(authSchemeRegistry)
                                      .proxyAuthenticationStrategy(proxyAuthenticationStrategy)
                                      .build();

        SdkHttpRequest request = SdkHttpRequest.builder()
                                               .method(SdkHttpMethod.GET)
                                               .uri(URI.create("https://example.com/test"))
                                               .build();

        HttpExecuteRequest executeRequest = HttpExecuteRequest.builder()
                                                              .request(request)
                                                              .build();

        HttpExecuteResponse response = httpClient.prepareRequest(executeRequest).call();


        assertThat(proxyStrategyCalled).isTrue();
        assertThat(response.httpResponse().statusCode()).isEqualTo(404);

        // Verify that the proxy received two CONNECT requests.
        mockProxy.verify(2, anyRequestedFor(anyUrl()));

        // Verify that the retried CONNECT request contains proxy authorization.
        mockProxy.verify(1, anyRequestedFor(anyUrl())
                              .withHeader("Proxy-Authorization", equalTo(BASIC_PROXY_AUTH_HEADER)));

    }
}
