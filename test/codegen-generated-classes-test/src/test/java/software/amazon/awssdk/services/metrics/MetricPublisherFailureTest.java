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
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import java.net.URI;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.metrics.MetricCollection;
import software.amazon.awssdk.metrics.MetricPublisher;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.protocolrestjson.ProtocolRestJsonAsyncClient;
import software.amazon.awssdk.services.protocolrestjson.ProtocolRestJsonClient;
import software.amazon.awssdk.services.protocolrestjson.model.AllTypesResponse;
import software.amazon.awssdk.services.protocolrestjson.model.EmptyModeledException;

/**
 * Verifies that an exception thrown by a {@link MetricPublisher} does not change the outcome of the API call and does not
 * stop the publishers configured after it.
 */
@WireMockTest
class MetricPublisherFailureTest {
    private static final String PUBLISHER_FAILURE_MESSAGE = "Duplicate key CredentialsFetchDuration";

    private MetricPublisher laterPublisher;
    private ProtocolRestJsonClient syncClient;
    private ProtocolRestJsonAsyncClient asyncClient;

    @BeforeEach
    void setup(WireMockRuntimeInfo wireMock) {
        laterPublisher = mock(MetricPublisher.class);
        URI endpoint = URI.create(wireMock.getHttpBaseUrl());
        StaticCredentialsProvider credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create("akid", "skid"));
        syncClient = ProtocolRestJsonClient.builder()
                                           .region(Region.US_WEST_2)
                                           .endpointOverride(endpoint)
                                           .credentialsProvider(credentials)
                                           .overrideConfiguration(this::configure)
                                           .build();
        asyncClient = ProtocolRestJsonAsyncClient.builder()
                                                 .region(Region.US_WEST_2)
                                                 .endpointOverride(endpoint)
                                                 .credentialsProvider(credentials)
                                                 .overrideConfiguration(this::configure)
                                                 .build();
    }

    @AfterEach
    void teardown() {
        syncClient.close();
        asyncClient.close();
    }

    @Test
    void syncCall_whenCallSucceedsAndPublisherThrows_returnsResponseAndPublishesToLaterPublisher() {
        stubSuccess();

        AllTypesResponse response = syncClient.allTypes();

        assertThat(response).isNotNull();
        verify(laterPublisher).publish(any(MetricCollection.class));
    }

    @Test
    void syncCall_whenCallFailsAndPublisherThrows_throwsServiceExceptionAndPublishesToLaterPublisher() {
        stubModeledError();

        assertThatThrownBy(() -> syncClient.allTypes()).isInstanceOf(EmptyModeledException.class)
                                                       .hasMessageContaining("Status Code: 400");
        verify(laterPublisher).publish(any(MetricCollection.class));
    }

    @Test
    void asyncCall_whenCallSucceedsAndPublisherThrows_completesWithResponseAndPublishesToLaterPublisher() {
        stubSuccess();

        AllTypesResponse response = asyncClient.allTypes().join();

        assertThat(response).isNotNull();
        verify(laterPublisher).publish(any(MetricCollection.class));
    }

    @Test
    void asyncCall_whenCallFailsAndPublisherThrows_failsWithServiceExceptionAndPublishesToLaterPublisher() {
        stubModeledError();

        assertThatThrownBy(() -> asyncClient.allTypes().join()).isInstanceOf(CompletionException.class)
                                                               .hasCauseInstanceOf(EmptyModeledException.class)
                                                               .hasMessageContaining("Status Code: 400");
        verify(laterPublisher).publish(any(MetricCollection.class));
    }

    private void configure(ClientOverrideConfiguration.Builder c) {
        c.addMetricPublisher(new ThrowingMetricPublisher())
         .addMetricPublisher(laterPublisher)
         .retryStrategy(b -> b.maxAttempts(1));
    }

    private static void stubSuccess() {
        stubFor(post(anyUrl()).willReturn(aResponse().withStatus(200).withBody("{}")));
    }

    private static void stubModeledError() {
        stubFor(post(anyUrl()).willReturn(aResponse().withStatus(400)
                                                     .withHeader("X-Amzn-Errortype", "EmptyModeledException")
                                                     .withBody("{}")));
    }

    private static final class ThrowingMetricPublisher implements MetricPublisher {
        @Override
        public void publish(MetricCollection metricCollection) {
            throw new IllegalStateException(PUBLISHER_FAILURE_MESSAGE);
        }

        @Override
        public void close() {
        }
    }
}
