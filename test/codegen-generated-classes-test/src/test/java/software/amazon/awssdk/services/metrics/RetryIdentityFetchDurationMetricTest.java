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

package software.amazon.awssdk.services.metrics;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.metrics.CoreMetric;
import software.amazon.awssdk.identity.spi.IdentityProvider;
import software.amazon.awssdk.identity.spi.ResolveIdentityRequest;
import software.amazon.awssdk.identity.spi.TokenIdentity;
import software.amazon.awssdk.metrics.MetricCollection;
import software.amazon.awssdk.metrics.MetricPublisher;
import software.amazon.awssdk.metrics.MetricRecord;
import software.amazon.awssdk.metrics.SdkMetric;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.retries.api.BackoffStrategy;
import software.amazon.awssdk.services.bearerauth.BearerauthAsyncClient;
import software.amazon.awssdk.services.bearerauth.BearerauthClient;
import software.amazon.awssdk.services.protocolrestjson.ProtocolRestJsonAsyncClient;
import software.amazon.awssdk.services.protocolrestjson.ProtocolRestJsonClient;

/**
 * Verifies that a retried API call reports the identity fetch duration once on the API call, for the first attempt, and once
 * on each retry attempt.
 */
@WireMockTest
class RetryIdentityFetchDurationMetricTest {
    private static final String SCENARIO = "retry";

    private MetricPublisher publisher;
    private URI endpoint;

    @BeforeEach
    void setup(WireMockRuntimeInfo wireMock) {
        publisher = mock(MetricPublisher.class);
        endpoint = URI.create(wireMock.getHttpBaseUrl());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void syncCall_withCredentialsAndRetries_reportsCredentialsFetchDurationOncePerLevel(int retries) {
        stubFailuresThenSuccess(retries);
        try (ProtocolRestJsonClient client = ProtocolRestJsonClient.builder()
                                                                   .region(Region.US_WEST_2)
                                                                   .endpointOverride(endpoint)
                                                                   .credentialsProvider(credentialsProvider())
                                                                   .overrideConfiguration(this::configure)
                                                                   .build()) {
            client.allTypes();
        }

        assertFetchDurationReportedOncePerLevel(CoreMetric.CREDENTIALS_FETCH_DURATION, retries);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void asyncCall_withCredentialsAndRetries_reportsCredentialsFetchDurationOncePerLevel(int retries) {
        stubFailuresThenSuccess(retries);
        try (ProtocolRestJsonAsyncClient client = ProtocolRestJsonAsyncClient.builder()
                                                                             .region(Region.US_WEST_2)
                                                                             .endpointOverride(endpoint)
                                                                             .credentialsProvider(credentialsProvider())
                                                                             .overrideConfiguration(this::configure)
                                                                             .build()) {
            client.allTypes().join();
        }

        assertFetchDurationReportedOncePerLevel(CoreMetric.CREDENTIALS_FETCH_DURATION, retries);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void syncCall_withTokenAndRetries_reportsTokenFetchDurationOncePerLevel(int retries) {
        stubFailuresThenSuccess(retries);
        try (BearerauthClient client = BearerauthClient.builder()
                                                       .region(Region.US_WEST_2)
                                                       .endpointOverride(endpoint)
                                                       .tokenProvider(new StaticTokenIdentityProvider())
                                                       .overrideConfiguration(this::configure)
                                                       .build()) {
            client.oneOperation(r -> { });
        }

        assertFetchDurationReportedOncePerLevel(CoreMetric.TOKEN_FETCH_DURATION, retries);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void asyncCall_withTokenAndRetries_reportsTokenFetchDurationOncePerLevel(int retries) {
        stubFailuresThenSuccess(retries);
        try (BearerauthAsyncClient client = BearerauthAsyncClient.builder()
                                                                 .region(Region.US_WEST_2)
                                                                 .endpointOverride(endpoint)
                                                                 .tokenProvider(new StaticTokenIdentityProvider())
                                                                 .overrideConfiguration(this::configure)
                                                                 .build()) {
            client.oneOperation(r -> { }).join();
        }

        assertFetchDurationReportedOncePerLevel(CoreMetric.TOKEN_FETCH_DURATION, retries);
    }

    private void configure(ClientOverrideConfiguration.Builder c) {
        c.addMetricPublisher(publisher)
         .retryStrategy(b -> b.maxAttempts(3).backoffStrategy(BackoffStrategy.retryImmediately()));
    }

    private void assertFetchDurationReportedOncePerLevel(SdkMetric<?> fetchDurationMetric, int retries) {
        ArgumentCaptor<MetricCollection> captor = ArgumentCaptor.forClass(MetricCollection.class);
        verify(publisher).publish(captor.capture());
        MetricCollection apiCall = captor.getValue();

        assertThat(apiCall.metricValues(CoreMetric.API_CALL_SUCCESSFUL)).containsExactly(true);
        assertThat(apiCall.metricValues(fetchDurationMetric)).hasSize(1);
        List<String> apiCallMetricNames = StreamSupport.stream(apiCall.spliterator(), false)
                                                       .map(MetricRecord::metric)
                                                       .map(SdkMetric::name)
                                                       .collect(Collectors.toList());
        assertThat(apiCallMetricNames).doesNotHaveDuplicates();

        List<MetricCollection> attempts = apiCall.children();
        assertThat(attempts).hasSize(retries + 1);
        assertThat(attempts.get(0).metricValues(fetchDurationMetric)).isEmpty();
        for (MetricCollection retryAttempt : attempts.subList(1, attempts.size())) {
            assertThat(retryAttempt.metricValues(fetchDurationMetric)).hasSize(1);
        }
    }

    private static void stubFailuresThenSuccess(int failures) {
        String state = STARTED;
        for (int i = 1; i <= failures; i++) {
            String nextState = "failure-" + i;
            stubFor(post(anyUrl()).inScenario(SCENARIO)
                                  .whenScenarioStateIs(state)
                                  .willReturn(aResponse().withStatus(500).withBody("{}"))
                                  .willSetStateTo(nextState));
            state = nextState;
        }
        stubFor(post(anyUrl()).inScenario(SCENARIO)
                              .whenScenarioStateIs(state)
                              .willReturn(aResponse().withStatus(200).withBody("{}")));
    }

    private static StaticCredentialsProvider credentialsProvider() {
        return StaticCredentialsProvider.create(AwsBasicCredentials.create("akid", "skid"));
    }

    private static final class StaticTokenIdentityProvider implements IdentityProvider<TokenIdentity> {
        @Override
        public Class<TokenIdentity> identityType() {
            return TokenIdentity.class;
        }

        @Override
        public CompletableFuture<TokenIdentity> resolveIdentity(ResolveIdentityRequest request) {
            return CompletableFuture.completedFuture(TokenIdentity.create("token"));
        }
    }
}
