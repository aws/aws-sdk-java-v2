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

package software.amazon.awssdk.core.internal.http.pipeline.stages.utils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.SelectedAuthScheme;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.core.metrics.CoreMetric;
import software.amazon.awssdk.http.auth.spi.scheme.AuthSchemeOption;
import software.amazon.awssdk.http.auth.spi.signer.HttpSigner;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
import software.amazon.awssdk.identity.spi.Identity;
import software.amazon.awssdk.identity.spi.IdentityProperty;
import software.amazon.awssdk.identity.spi.IdentityProvider;
import software.amazon.awssdk.identity.spi.ResolveIdentityRequest;
import software.amazon.awssdk.identity.spi.TokenIdentity;
import software.amazon.awssdk.metrics.MetricCollection;
import software.amazon.awssdk.metrics.MetricCollector;
import software.amazon.awssdk.utils.CompletableFutureUtils;

class IdentityResolutionHelperTest {
    private static final IdentityProperty<String> TEST_PROPERTY =
        IdentityProperty.create(IdentityResolutionHelperTest.class, "TestProperty");
    private static final AwsCredentialsIdentity CREDENTIALS = AwsCredentialsIdentity.create("akid", "skid");

    @Test
    void reResolveIdentityForRetry_whenNoSelectedAuthScheme_doesNothing() {
        ExecutionAttributes attributes = new ExecutionAttributes();

        IdentityResolutionHelper.reResolveIdentityForRetry(attributes);

        assertThat(attributes.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME)).isNull();
    }

    @SuppressWarnings("deprecation")
    @Test
    void reResolveIdentityForRetry_whenNoIdentityProvider_keepsIdentity() {
        SelectedAuthScheme<TestIdentity> scheme =
            new SelectedAuthScheme<>(CompletableFuture.completedFuture(new TestIdentity("original")),
                                     mockSigner(),
                                     AuthSchemeOption.builder().schemeId("test").build());
        ExecutionAttributes attributes = attributesWith(scheme);

        IdentityResolutionHelper.reResolveIdentityForRetry(attributes);

        assertThat(attributes.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME)).isSameAs(scheme);
    }

    @Test
    void reResolveIdentityForRetry_replacesIdentityWithNewlyResolvedOne_andPreservesOtherFields() {
        CountingIdentityProvider provider = new CountingIdentityProvider();
        HttpSigner<TestIdentity> signer = mockSigner();
        AuthSchemeOption option = AuthSchemeOption.builder().schemeId("test").build();
        SelectedAuthScheme<TestIdentity> scheme = SelectedAuthScheme.<TestIdentity>builder()
                                                                    .identity(CompletableFuture.completedFuture(
                                                                        new TestIdentity("original")))
                                                                    .signer(signer)
                                                                    .authSchemeOption(option)
                                                                    .identityProvider(provider)
                                                                    .build();
        ExecutionAttributes attributes = attributesWith(scheme);

        IdentityResolutionHelper.reResolveIdentityForRetry(attributes);

        SelectedAuthScheme<?> updated = attributes.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME);
        assertThat(provider.resolveCount()).isEqualTo(1);
        assertThat(((TestIdentity) updated.identity().join()).name()).isEqualTo("resolved-1");
        assertThat(updated.signer()).isSameAs(signer);
        assertThat(updated.authSchemeOption()).isSameAs(option);
        assertThat(updated.identityProvider()).isSameAs(provider);
    }

    @Test
    void reResolveIdentityForRetry_eachCallResolvesAgain() {
        CountingIdentityProvider provider = new CountingIdentityProvider();
        ExecutionAttributes attributes = attributesWith(schemeWith(provider, AuthSchemeOption.builder().schemeId("test").build()));

        IdentityResolutionHelper.reResolveIdentityForRetry(attributes);
        IdentityResolutionHelper.reResolveIdentityForRetry(attributes);

        SelectedAuthScheme<?> updated = attributes.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME);
        assertThat(provider.resolveCount()).isEqualTo(2);
        assertThat(((TestIdentity) updated.identity().join()).name()).isEqualTo("resolved-2");
    }

    @Test
    void reResolveIdentityForRetry_passesIdentityPropertiesOfAuthSchemeOption() {
        CountingIdentityProvider provider = new CountingIdentityProvider();
        AuthSchemeOption option = AuthSchemeOption.builder()
                                                  .schemeId("test")
                                                  .putIdentityProperty(TEST_PROPERTY, "property-value")
                                                  .build();
        ExecutionAttributes attributes = attributesWith(schemeWith(provider, option));

        IdentityResolutionHelper.reResolveIdentityForRetry(attributes);

        assertThat(provider.requests()).hasSize(1);
        assertThat(provider.requests().get(0).property(TEST_PROPERTY)).isEqualTo("property-value");
    }

    @Test
    void reResolveIdentityForRetry_whenProviderThrows_storesFailureAsIdentity() {
        RuntimeException failure = new RuntimeException("resolve failed");
        IdentityProvider<TestIdentity> provider = new CountingIdentityProvider() {
            @Override
            public CompletableFuture<TestIdentity> resolveIdentity(ResolveIdentityRequest request) {
                throw failure;
            }
        };
        ExecutionAttributes attributes = attributesWith(schemeWith(provider, AuthSchemeOption.builder().schemeId("test").build()));

        IdentityResolutionHelper.reResolveIdentityForRetry(attributes);

        SelectedAuthScheme<?> updated = attributes.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME);
        assertThatThrownBy(() -> updated.identity().join()).isInstanceOf(CompletionException.class)
                                                           .hasCause(failure);
    }

    @Test
    void reResolveIdentityForRetry_withCredentialsProvider_doesNotReportToApiCallMetricCollector() {
        MetricCollector apiCallCollector = MetricCollector.create("ApiCall");
        ExecutionAttributes attributes = attributesWith(schemeWith(new FixedIdentityProvider<>(AwsCredentialsIdentity.class,
                                                                                              CREDENTIALS)));
        attributes.putAttribute(SdkExecutionAttribute.API_CALL_METRIC_COLLECTOR, apiCallCollector);

        IdentityResolutionHelper.reResolveIdentityForRetry(attributes);

        assertThat(apiCallCollector.collect().metricValues(CoreMetric.CREDENTIALS_FETCH_DURATION)).isEmpty();
    }

    @Test
    void reportRetryIdentityFetchDuration_afterCredentialsReResolved_reportsCredentialsFetchDurationOnAttempt() {
        ExecutionAttributes attributes = attributesWith(schemeWith(new FixedIdentityProvider<>(AwsCredentialsIdentity.class,
                                                                                              CREDENTIALS)));
        MetricCollector attemptCollector = MetricCollector.create("ApiCallAttempt");

        IdentityResolutionHelper.reResolveIdentityForRetry(attributes);
        IdentityResolutionHelper.reportRetryIdentityFetchDuration(attributes, attemptCollector);

        MetricCollection attempt = attemptCollector.collect();
        assertThat(attempt.metricValues(CoreMetric.CREDENTIALS_FETCH_DURATION)).hasSize(1);
        assertThat(attempt.metricValues(CoreMetric.TOKEN_FETCH_DURATION)).isEmpty();
    }

    @Test
    void reportRetryIdentityFetchDuration_afterTokenReResolved_reportsTokenFetchDurationOnAttempt() {
        TokenIdentity token = () -> "token";
        ExecutionAttributes attributes = attributesWith(schemeWith(new FixedIdentityProvider<>(TokenIdentity.class, token)));
        MetricCollector attemptCollector = MetricCollector.create("ApiCallAttempt");

        IdentityResolutionHelper.reResolveIdentityForRetry(attributes);
        IdentityResolutionHelper.reportRetryIdentityFetchDuration(attributes, attemptCollector);

        MetricCollection attempt = attemptCollector.collect();
        assertThat(attempt.metricValues(CoreMetric.TOKEN_FETCH_DURATION)).hasSize(1);
        assertThat(attempt.metricValues(CoreMetric.CREDENTIALS_FETCH_DURATION)).isEmpty();
    }

    @Test
    void reportRetryIdentityFetchDuration_calledTwiceForOneReResolution_reportsOnlyOnFirstAttemptCollector() {
        ExecutionAttributes attributes = attributesWith(schemeWith(new FixedIdentityProvider<>(AwsCredentialsIdentity.class,
                                                                                              CREDENTIALS)));
        MetricCollector firstCollector = MetricCollector.create("ApiCallAttempt");
        MetricCollector secondCollector = MetricCollector.create("ApiCallAttempt");

        IdentityResolutionHelper.reResolveIdentityForRetry(attributes);
        IdentityResolutionHelper.reportRetryIdentityFetchDuration(attributes, firstCollector);
        IdentityResolutionHelper.reportRetryIdentityFetchDuration(attributes, secondCollector);

        assertThat(firstCollector.collect().metricValues(CoreMetric.CREDENTIALS_FETCH_DURATION)).hasSize(1);
        assertThat(secondCollector.collect().metricValues(CoreMetric.CREDENTIALS_FETCH_DURATION)).isEmpty();
    }

    @Test
    void reportRetryIdentityFetchDuration_whenIdentityNotReResolved_reportsNothing() {
        ExecutionAttributes attributes = attributesWith(schemeWith(new FixedIdentityProvider<>(AwsCredentialsIdentity.class,
                                                                                              CREDENTIALS)));
        MetricCollector attemptCollector = MetricCollector.create("ApiCallAttempt");

        IdentityResolutionHelper.reportRetryIdentityFetchDuration(attributes, attemptCollector);

        assertThat(attemptCollector.collect().metricValues(CoreMetric.CREDENTIALS_FETCH_DURATION)).isEmpty();
    }

    @Test
    void reportRetryIdentityFetchDuration_whenIdentityTypeHasNoMetric_reportsNothing() {
        ExecutionAttributes attributes = attributesWith(schemeWith(new CountingIdentityProvider(),
                                                                   AuthSchemeOption.builder().schemeId("test").build()));
        MetricCollector attemptCollector = MetricCollector.create("ApiCallAttempt");

        IdentityResolutionHelper.reResolveIdentityForRetry(attributes);
        IdentityResolutionHelper.reportRetryIdentityFetchDuration(attributes, attemptCollector);

        MetricCollection attempt = attemptCollector.collect();
        assertThat(attempt.metricValues(CoreMetric.CREDENTIALS_FETCH_DURATION)).isEmpty();
        assertThat(attempt.metricValues(CoreMetric.TOKEN_FETCH_DURATION)).isEmpty();
    }

    @Test
    void reportRetryIdentityFetchDuration_whenResolutionStillPending_reportsOnceResolutionCompletes() {
        CompletableFuture<AwsCredentialsIdentity> pendingIdentity = new CompletableFuture<>();
        IdentityProvider<AwsCredentialsIdentity> provider = new IdentityProvider<AwsCredentialsIdentity>() {
            @Override
            public Class<AwsCredentialsIdentity> identityType() {
                return AwsCredentialsIdentity.class;
            }

            @Override
            public CompletableFuture<AwsCredentialsIdentity> resolveIdentity(ResolveIdentityRequest request) {
                return pendingIdentity;
            }
        };
        ExecutionAttributes attributes = attributesWith(schemeWith(provider));
        MetricCollector attemptCollector = MetricCollector.create("ApiCallAttempt");

        IdentityResolutionHelper.reResolveIdentityForRetry(attributes);
        IdentityResolutionHelper.reportRetryIdentityFetchDuration(attributes, attemptCollector);
        assertThat(attemptCollector.collect().metricValues(CoreMetric.CREDENTIALS_FETCH_DURATION)).isEmpty();

        pendingIdentity.complete(CREDENTIALS);

        assertThat(attemptCollector.collect().metricValues(CoreMetric.CREDENTIALS_FETCH_DURATION)).hasSize(1);
    }

    @Test
    void reportRetryIdentityFetchDuration_whenResolutionFails_stillReportsDuration() {
        IdentityProvider<AwsCredentialsIdentity> provider = new IdentityProvider<AwsCredentialsIdentity>() {
            @Override
            public Class<AwsCredentialsIdentity> identityType() {
                return AwsCredentialsIdentity.class;
            }

            @Override
            public CompletableFuture<AwsCredentialsIdentity> resolveIdentity(ResolveIdentityRequest request) {
                return CompletableFutureUtils.failedFuture(new RuntimeException("resolve failed"));
            }
        };
        ExecutionAttributes attributes = attributesWith(schemeWith(provider));
        MetricCollector attemptCollector = MetricCollector.create("ApiCallAttempt");

        IdentityResolutionHelper.reResolveIdentityForRetry(attributes);
        IdentityResolutionHelper.reportRetryIdentityFetchDuration(attributes, attemptCollector);

        assertThat(attemptCollector.collect().metricValues(CoreMetric.CREDENTIALS_FETCH_DURATION)).hasSize(1);
    }

    private static <T extends Identity> SelectedAuthScheme<T> schemeWith(IdentityProvider<T> provider) {
        return SelectedAuthScheme.<T>builder()
                                 .identity(new CompletableFuture<>())
                                 .signer(mockSigner())
                                 .authSchemeOption(AuthSchemeOption.builder().schemeId("test").build())
                                 .identityProvider(provider)
                                 .build();
    }

    private static SelectedAuthScheme<TestIdentity> schemeWith(IdentityProvider<TestIdentity> provider,
                                                               AuthSchemeOption option) {
        return SelectedAuthScheme.<TestIdentity>builder()
                                 .identity(CompletableFuture.completedFuture(new TestIdentity("original")))
                                 .signer(mockSigner())
                                 .authSchemeOption(option)
                                 .identityProvider(provider)
                                 .build();
    }

    private static ExecutionAttributes attributesWith(SelectedAuthScheme<?> scheme) {
        ExecutionAttributes attributes = new ExecutionAttributes();
        attributes.putAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME, scheme);
        return attributes;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Identity> HttpSigner<T> mockSigner() {
        return (HttpSigner<T>) mock(HttpSigner.class);
    }

    private static final class TestIdentity implements Identity {
        private final String name;

        TestIdentity(String name) {
            this.name = name;
        }

        String name() {
            return name;
        }
    }

    private static class CountingIdentityProvider implements IdentityProvider<TestIdentity> {
        private final AtomicInteger resolveCount = new AtomicInteger();
        private final List<ResolveIdentityRequest> requests = new CopyOnWriteArrayList<>();

        @Override
        public Class<TestIdentity> identityType() {
            return TestIdentity.class;
        }

        @Override
        public CompletableFuture<TestIdentity> resolveIdentity(ResolveIdentityRequest request) {
            requests.add(request);
            return CompletableFuture.completedFuture(new TestIdentity("resolved-" + resolveCount.incrementAndGet()));
        }

        int resolveCount() {
            return resolveCount.get();
        }

        List<ResolveIdentityRequest> requests() {
            return requests;
        }
    }

    private static final class FixedIdentityProvider<T extends Identity> implements IdentityProvider<T> {
        private final Class<T> identityType;
        private final T identity;

        FixedIdentityProvider(Class<T> identityType, T identity) {
            this.identityType = identityType;
            this.identity = identity;
        }

        @Override
        public Class<T> identityType() {
            return identityType;
        }

        @Override
        public CompletableFuture<T> resolveIdentity(ResolveIdentityRequest request) {
            return CompletableFuture.completedFuture(identity);
        }
    }
}
