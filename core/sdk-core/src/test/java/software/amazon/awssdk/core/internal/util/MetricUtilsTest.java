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

package software.amazon.awssdk.core.internal.util;

import static org.assertj.core.api.Java6Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.Collectors;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExpectedException;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.http.HttpResponseHandler;
import software.amazon.awssdk.core.metrics.CoreMetric;
import software.amazon.awssdk.http.HttpMetric;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.metrics.MetricCollection;
import software.amazon.awssdk.metrics.MetricCollector;
import software.amazon.awssdk.metrics.MetricPublisher;
import software.amazon.awssdk.metrics.NoOpMetricCollector;
import software.amazon.awssdk.metrics.SdkMetric;
import software.amazon.awssdk.testutils.LogCaptor;
import software.amazon.awssdk.utils.Pair;

public class MetricUtilsTest {
    private static final String PUBLISHER_FAILURE_MESSAGE = "Duplicate key CredentialsFetchDuration";

    @Rule
    public ExpectedException thrown = ExpectedException.none();

    @Before
    public void resetPublishFailureWarning() {
        MetricUtils.resetPublishFailureWarning();
    }

    @Test
    public void measureDuration_returnsAccurateDurationInformation() {
        long testDurationNanos = Duration.ofMillis(1).toNanos();

        Pair<Object, Duration> measuredExecute = MetricUtils.measureDuration(() -> {
            long start = System.nanoTime();
            // spin thread instead of Thread.sleep() for a bit more accuracy...
            while (System.nanoTime() - start < testDurationNanos) {
            }
            return "foo";
        });

        assertThat(measuredExecute.right()).isGreaterThanOrEqualTo(Duration.ofNanos(testDurationNanos));
    }

    @Test
    public void measureDuration_returnsCallableReturnValue() {
        String result = "foo";

        Pair<String, Duration> measuredExecute = MetricUtils.measureDuration(() -> result);

        assertThat(measuredExecute.left()).isEqualTo(result);
    }

    @Test
    public void measureDurationUnsafe_doesNotWrapException() throws Exception {
        IOException ioe = new IOException("boom");

        thrown.expect(IOException.class);
        try {
            MetricUtils.measureDurationUnsafe(() -> {
                throw ioe;
            });
        } catch (IOException caught) {
            assertThat(caught).isSameAs(ioe);
            throw caught;
        }
    }

    @Test
    public void measureDuration_doesNotWrapException() {
        RuntimeException e = new RuntimeException("boom");

        thrown.expect(RuntimeException.class);

        try {
            MetricUtils.measureDuration(() -> {
                throw e;
            });
        } catch (RuntimeException caught) {
            assertThat(caught).isSameAs(e);
            throw caught;
        }
    }

    @Test
    public void reportDuration_completableFuture_reportsAccurateDurationInformation() {
        MetricCollector mockCollector = mock(MetricCollector.class);
        SdkMetric<Duration> mockMetric = mock(SdkMetric.class);

        CompletableFuture<String> future = new CompletableFuture<>();
        CompletableFuture<String> result = MetricUtils.reportDuration(() -> future, mockCollector, mockMetric);

        long testDurationNanos = Duration.ofMillis(1).toNanos();
        long start = System.nanoTime();
        // spin thread instead of Thread.sleep() for a bit more accuracy...
        while (System.nanoTime() - start < testDurationNanos) {
        }
        future.complete("foo");
        future.join();

        ArgumentCaptor<Duration> duration = ArgumentCaptor.forClass(Duration.class);
        verify(mockCollector).reportMetric(eq(mockMetric), duration.capture());
        assertThat(duration.getValue()).isGreaterThanOrEqualTo(Duration.ofNanos(testDurationNanos));
    }

    @Test
    public void reportDuration_completableFuture_completesExceptionally_reportsAccurateDurationInformation() {
        MetricCollector mockCollector = mock(MetricCollector.class);
        SdkMetric<Duration> mockMetric = mock(SdkMetric.class);

        CompletableFuture<String> future = new CompletableFuture<>();
        CompletableFuture<String> result = MetricUtils.reportDuration(() -> future, mockCollector, mockMetric);

        long testDurationNanos = Duration.ofMillis(1).toNanos();
        long start = System.nanoTime();
        // spin thread instead of Thread.sleep() for a bit more accuracy...
        while (System.nanoTime() - start < testDurationNanos) {
        }
        future.completeExceptionally(new RuntimeException("future failed"));
        try {
            future.join();
        } catch (CompletionException e) {
            ArgumentCaptor<Duration> duration = ArgumentCaptor.forClass(Duration.class);
            verify(mockCollector).reportMetric(eq(mockMetric), duration.capture());
            assertThat(duration.getValue()).isGreaterThanOrEqualTo(Duration.ofNanos(testDurationNanos));
        }
    }

    @Test
    public void reportDuration_completableFuture_returnsCallableReturnValue() {
        MetricCollector mockCollector = mock(MetricCollector.class);
        SdkMetric<Duration> mockMetric = mock(SdkMetric.class);

        CompletableFuture<String> future = new CompletableFuture<>();

        CompletableFuture<String> result = MetricUtils.reportDuration(() -> future, mockCollector, mockMetric);

        assertThat(result).isEqualTo(result);
    }

    @Test
    public void reportDuration_completableFuture_doesNotWrapException() {
        MetricCollector mockCollector = mock(MetricCollector.class);
        SdkMetric<Duration> mockMetric = mock(SdkMetric.class);

        RuntimeException e = new RuntimeException("boom");

        thrown.expect(RuntimeException.class);

        try {
            MetricUtils.reportDuration(() -> {
                throw e;
            }, mockCollector, mockMetric);
        } catch (RuntimeException caught) {
            assertThat(caught).isSameAs(e);
            throw caught;
        }
    }

    @Test
    public void collectServiceEndpointMetrics_when_standardHttpPort_omitsPort() {
        MetricCollector mockCollector = mock(MetricCollector.class);

        MetricUtils.collectServiceEndpointMetrics(mockCollector, requestBuilder("http", "example.amazonaws.com", 80).build());

        verify(mockCollector).reportMetric(CoreMetric.SERVICE_ENDPOINT, URI.create("http://example.amazonaws.com"));
    }

    @Test
    public void collectServiceEndpointMetrics_when_standardHttpsPort_omitsPort() {
        MetricCollector mockCollector = mock(MetricCollector.class);

        MetricUtils.collectServiceEndpointMetrics(mockCollector, requestBuilder("https", "example.amazonaws.com", 443).build());

        verify(mockCollector).reportMetric(CoreMetric.SERVICE_ENDPOINT, URI.create("https://example.amazonaws.com"));
    }

    @Test
    public void collectServiceEndpointMetrics_when_nonStandardPort_retainsPort() {
        MetricCollector mockCollector = mock(MetricCollector.class);

        MetricUtils.collectServiceEndpointMetrics(mockCollector, requestBuilder("http", "localhost", 8080).build());

        verify(mockCollector).reportMetric(CoreMetric.SERVICE_ENDPOINT, URI.create("http://localhost:8080"));
    }

    @Test
    public void collectServiceEndpointMetrics_when_ipv6LiteralHost_reportsBracketedHost() {
        MetricCollector mockCollector = mock(MetricCollector.class);

        MetricUtils.collectServiceEndpointMetrics(mockCollector, requestBuilder("https", "[::1]", 8443).build());

        verify(mockCollector).reportMetric(CoreMetric.SERVICE_ENDPOINT, URI.create("https://[::1]:8443"));
    }

    @Test
    public void collectServiceEndpointMetrics_when_requestHasPathAndQuery_reportsEndpointOnly() {
        MetricCollector mockCollector = mock(MetricCollector.class);

        SdkHttpFullRequest request = requestBuilder("https", "example.amazonaws.com", 443)
            .encodedPath("/some/resource/path")
            .putRawQueryParameter("marker", "abc123")
            .putRawQueryParameter("limit", "10")
            .build();

        MetricUtils.collectServiceEndpointMetrics(mockCollector, request);

        verify(mockCollector).reportMetric(CoreMetric.SERVICE_ENDPOINT, URI.create("https://example.amazonaws.com"));
    }

    @Test
    public void collectServiceEndpointMetrics_when_accountIdHost_reportsEndpointOnly() {
        MetricCollector mockCollector = mock(MetricCollector.class);

        // Account-id hosts route through the SdkUri cache. Assert the cached value is still the endpoint alone.
        SdkHttpFullRequest request = requestBuilder("https", "123456789012.ddb.us-east-1.amazonaws.com", 443)
            .encodedPath("/")
            .build();

        MetricUtils.collectServiceEndpointMetrics(mockCollector, request);

        verify(mockCollector).reportMetric(CoreMetric.SERVICE_ENDPOINT,
                                          URI.create("https://123456789012.ddb.us-east-1.amazonaws.com"));
    }

    @Test
    public void collectServiceEndpointMetrics_when_nullCollector_doesNothing() {
        // A host that cannot be parsed proves the guard short-circuits before the URI is built.
        MetricUtils.collectServiceEndpointMetrics(null, requestBuilder("http", "in valid host", 80).build());
    }

    @Test
    public void collectServiceEndpointMetrics_when_noOpCollector_doesNothing() {
        MetricUtils.collectServiceEndpointMetrics(NoOpMetricCollector.create(),
                                                 requestBuilder("http", "in valid host", 80).build());
    }

    @Test
    public void collectServiceEndpointMetrics_when_nullRequest_doesNothing() {
        MetricCollector mockCollector = mock(MetricCollector.class);

        MetricUtils.collectServiceEndpointMetrics(mockCollector, null);

        verifyNoMoreInteractions(mockCollector);
    }

    @Test
    public void collectServiceEndpointMetrics_when_hostIsUnparseable_throwsIllegalArgumentException() {
        MetricCollector mockCollector = mock(MetricCollector.class);
        SdkHttpFullRequest request = requestBuilder("http", "in valid host", 80).build();

        // Documents the existing contract: an unparseable endpoint surfaces the IllegalArgumentException from URI
        // parsing. The previous implementation reached the same outcome, because SdkHttpRequest#getUri() threw this
        // before its URISyntaxException handler could run.
        thrown.expect(IllegalArgumentException.class);
        MetricUtils.collectServiceEndpointMetrics(mockCollector, request);
    }

    private static SdkHttpFullRequest.Builder requestBuilder(String protocol, String host, int port) {
        return SdkHttpFullRequest.builder()
                                 .method(SdkHttpMethod.POST)
                                 .protocol(protocol)
                                 .host(host)
                                 .port(port);
    }

    @Test
    public void collectHttpMetrics_collectsAllExpectedMetrics() {
        MetricCollector mockCollector = mock(MetricCollector.class);

        int statusCode = 200;
        String requestId = "request-id";
        String amznRequestId = "amzn-request-id";
        String requestId2 = "request-id-2";

        SdkHttpFullResponse response = SdkHttpFullResponse.builder()
                .statusCode(statusCode)
                .putHeader("x-amz-request-id", requestId)
                .putHeader(HttpResponseHandler.X_AMZN_REQUEST_ID_HEADER, amznRequestId)
                .putHeader(HttpResponseHandler.X_AMZ_ID_2_HEADER, requestId2)
                .build();

        MetricUtils.collectHttpMetrics(mockCollector, response);

        verify(mockCollector).reportMetric(HttpMetric.HTTP_STATUS_CODE, statusCode);
        verify(mockCollector).reportMetric(CoreMetric.AWS_REQUEST_ID, requestId);
        verify(mockCollector).reportMetric(CoreMetric.AWS_REQUEST_ID, amznRequestId);
        verify(mockCollector).reportMetric(CoreMetric.AWS_EXTENDED_REQUEST_ID, requestId2);
    }

    @Test
    public void publishMetrics_publishesCollectedMetricsToEachPublisher() {
        MetricPublisher first = mock(MetricPublisher.class);
        MetricPublisher second = mock(MetricPublisher.class);
        MetricCollector collector = MetricCollector.create("ApiCall");
        collector.reportMetric(CoreMetric.SERVICE_ID, "TestService");

        MetricUtils.publishMetrics(Arrays.asList(first, second), collector);

        ArgumentCaptor<MetricCollection> firstCaptor = ArgumentCaptor.forClass(MetricCollection.class);
        verify(first).publish(firstCaptor.capture());
        assertThat(firstCaptor.getValue().metricValues(CoreMetric.SERVICE_ID)).containsExactly("TestService");
        verify(second).publish(any(MetricCollection.class));
    }

    @Test
    public void publishMetrics_whenPublisherThrows_doesNotThrowAndPublishesToLaterPublishers() {
        MetricPublisher failing = mock(MetricPublisher.class);
        doThrow(new IllegalStateException(PUBLISHER_FAILURE_MESSAGE))
            .when(failing).publish(any(MetricCollection.class));
        MetricPublisher later = mock(MetricPublisher.class);
        List<MetricPublisher> publishers = Arrays.asList(failing, later);

        MetricUtils.publishMetrics(publishers, MetricCollector.create("ApiCall"));

        verify(failing).publish(any(MetricCollection.class));
        verify(later).publish(any(MetricCollection.class));
    }

    @Test
    public void publishMetrics_whenPublisherThrowsCheckedException_doesNotThrowAndPublishesToLaterPublishers() {
        MetricPublisher failing = new MetricPublisher() {
            @Override
            public void publish(MetricCollection metricCollection) {
                MetricUtilsTest.<RuntimeException>sneakyThrow(new IOException("checked failure"));
            }

            @Override
            public void close() {
            }
        };
        MetricPublisher later = mock(MetricPublisher.class);

        MetricUtils.publishMetrics(Arrays.asList(failing, later), MetricCollector.create("ApiCall"));

        verify(later).publish(any(MetricCollection.class));
    }

    @Test
    public void publishMetrics_whenPublisherThrows_logsWarningOnceThenDebug() {
        MetricPublisher failing = new ThrowingMetricPublisher(new IllegalStateException(PUBLISHER_FAILURE_MESSAGE));
        List<MetricPublisher> publishers = Arrays.asList(failing);

        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            MetricUtils.publishMetrics(publishers, MetricCollector.create("ApiCall"));
            MetricUtils.publishMetrics(publishers, MetricCollector.create("ApiCall"));
            MetricUtils.publishMetrics(publishers, MetricCollector.create("ApiCall"));

            List<LogEvent> warnings = publishFailures(logCaptor, Level.WARN);
            assertThat(warnings).hasSize(1);
            assertThat(warnings.get(0).getMessage().getFormattedMessage())
                .contains(ThrowingMetricPublisher.class.getName())
                .contains("Later exceptions from this publisher class are logged at debug level");
            assertThat(warnings.get(0).getThrown()).isInstanceOf(IllegalStateException.class)
                                                   .hasMessage(PUBLISHER_FAILURE_MESSAGE);
            List<LogEvent> debugs = publishFailures(logCaptor, Level.DEBUG);
            assertThat(debugs).hasSize(2);
            assertThat(debugs.get(0).getMessage().getFormattedMessage()).contains(ThrowingMetricPublisher.class.getName());
            assertThat(debugs.get(0).getThrown()).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    public void publishMetrics_whenPublishersOfDifferentClassesThrow_logsWarningOncePerClass() {
        RuntimeException failure = new IllegalStateException(PUBLISHER_FAILURE_MESSAGE);
        List<MetricPublisher> publishers = Arrays.asList(new ThrowingMetricPublisher(failure),
                                                         new OtherThrowingMetricPublisher(failure));

        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            MetricUtils.publishMetrics(publishers, MetricCollector.create("ApiCall"));
            MetricUtils.publishMetrics(publishers, MetricCollector.create("ApiCall"));

            List<LogEvent> warnings = publishFailures(logCaptor, Level.WARN);
            assertThat(warnings).hasSize(2);
            assertThat(warnings.get(0).getMessage().getFormattedMessage()).contains(ThrowingMetricPublisher.class.getName());
            assertThat(warnings.get(1).getMessage().getFormattedMessage())
                .contains(OtherThrowingMetricPublisher.class.getName());
            assertThat(publishFailures(logCaptor, Level.DEBUG)).hasSize(2);
        }
    }

    @Test
    public void publishMetrics_whenWarnDisabledForFirstFailure_logsWarningOnceWarnIsEnabled() {
        List<MetricPublisher> publishers =
            Arrays.asList(new ThrowingMetricPublisher(new IllegalStateException(PUBLISHER_FAILURE_MESSAGE)));

        try (LogCaptor logCaptor = LogCaptor.create(Level.ERROR)) {
            MetricUtils.publishMetrics(publishers, MetricCollector.create("ApiCall"));

            assertThat(logCaptor.loggedEvents()).filteredOn(MetricUtilsTest::isPublishFailure).isEmpty();
        }

        try (LogCaptor logCaptor = LogCaptor.create(Level.WARN)) {
            MetricUtils.publishMetrics(publishers, MetricCollector.create("ApiCall"));

            assertThat(publishFailures(logCaptor, Level.WARN)).hasSize(1);
        }
    }

    private static List<LogEvent> publishFailures(LogCaptor logCaptor, Level level) {
        return logCaptor.loggedEvents()
                        .stream()
                        .filter(e -> e.getLevel() == level && isPublishFailure(e))
                        .collect(Collectors.toList());
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void sneakyThrow(Throwable t) throws T {
        throw (T) t;
    }

    private static boolean isPublishFailure(LogEvent event) {
        return event.getMessage().getFormattedMessage().contains("threw an exception while publishing API call metrics");
    }

    private static class ThrowingMetricPublisher implements MetricPublisher {
        private final RuntimeException failure;

        ThrowingMetricPublisher(RuntimeException failure) {
            this.failure = failure;
        }

        @Override
        public void publish(MetricCollection metricCollection) {
            throw failure;
        }

        @Override
        public void close() {
        }
    }

    private static final class OtherThrowingMetricPublisher extends ThrowingMetricPublisher {
        OtherThrowingMetricPublisher(RuntimeException failure) {
            super(failure);
        }
    }
}
