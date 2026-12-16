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

package software.amazon.awssdk.core.internal.http.pipeline.stages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static software.amazon.awssdk.core.client.config.SdkClientOption.SYNC_HTTP_CLIENT;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.http.ExecutionContext;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.internal.InternalCoreExecutionAttribute;
import software.amazon.awssdk.core.internal.SdkInternalTestAdvancedClientOption;
import software.amazon.awssdk.core.internal.http.HttpClientDependencies;
import software.amazon.awssdk.core.internal.http.RequestExecutionContext;
import software.amazon.awssdk.core.internal.http.timers.TimeoutTracker;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.http.ExecutableHttpRequest;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.ResponseTimingHttpRequest;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.metrics.MetricCollector;
import software.amazon.awssdk.testutils.LogCaptor;
import software.amazon.awssdk.utils.io.LengthAwareInputStream;
import utils.ValidSdkObjects;

public class MakeHttpRequestStageTest {

    private SdkHttpClient mockClient;

    private MakeHttpRequestStage stage;

    @BeforeEach
    public void setup() throws IOException {
        mockClient = mock(SdkHttpClient.class);
        SdkClientConfiguration config = SdkClientConfiguration.builder().option(SYNC_HTTP_CLIENT, mockClient).build();
        stage = new MakeHttpRequestStage(HttpClientDependencies.builder().clientConfiguration(config).build());
    }

    @Test
    public void testExecute_contextContainsMetricCollector_addsChildToExecuteRequest() {
        SdkHttpFullRequest sdkRequest = SdkHttpFullRequest.builder()
                .method(SdkHttpMethod.GET)
                .host("mybucket.s3.us-west-2.amazonaws.com")
                .protocol("https")
                .build();

        MetricCollector mockCollector = mock(MetricCollector.class);
        MetricCollector childCollector = mock(MetricCollector.class);

        when(mockCollector.createChild(any(String.class))).thenReturn(childCollector);

        ExecutionContext executionContext = ExecutionContext.builder()
                                                            .executionAttributes(new ExecutionAttributes())
                                                            .build();

        RequestExecutionContext context = RequestExecutionContext.builder()
                .originalRequest(ValidSdkObjects.sdkRequest())
                .executionContext(executionContext)
                .build();

        context.attemptMetricCollector(mockCollector);
        context.apiCallAttemptTimeoutTracker(mock(TimeoutTracker.class));
        context.apiCallTimeoutTracker(mock(TimeoutTracker.class));

        try {
            stage.execute(sdkRequest, context);
        } catch (Exception e) {
            // ignored, don't really care about successful execution of the stage in this case
        } finally {
            ArgumentCaptor<HttpExecuteRequest> httpRequestCaptor = ArgumentCaptor.forClass(HttpExecuteRequest.class);

            verify(mockCollector).createChild(eq("HttpClient"));
            verify(mockClient).prepareRequest(httpRequestCaptor.capture());
            assertThat(httpRequestCaptor.getValue().metricCollector()).contains(childCollector);
        }
    }

    @Test
    void execute_whenHeaderCallbackRuns_recordsFirstHeaderReceiptTime() throws Exception {
        Instant startTime = Instant.parse("2026-01-02T03:04:00Z");
        Instant headerReceiptTime = startTime.plusSeconds(5);
        Instant callCompletionTime = headerReceiptTime.plusSeconds(30);
        AtomicReference<Instant> clockTime = new AtomicReference<>(startTime);
        stage = stageWithClock(clockTime);
        AtomicReference<Runnable> callback = new AtomicReference<>();
        ResponseTimingHttpRequest executableRequest = mock(ResponseTimingHttpRequest.class);
        when(mockClient.prepareRequest(any())).thenReturn(executableRequest);
        doAnswer(invocation -> {
            callback.set(invocation.getArgument(0));
            return null;
        }).when(executableRequest).responseHeadersReceivedCallback(any(Runnable.class));
        when(executableRequest.call()).thenAnswer(invocation -> {
            clockTime.set(headerReceiptTime);
            callback.get().run();
            clockTime.set(headerReceiptTime.plusSeconds(1));
            callback.get().run();
            clockTime.set(callCompletionTime);
            return HttpExecuteResponse.builder().response(SdkHttpFullResponse.builder().statusCode(200).build()).build();
        });
        RequestExecutionContext context = timingContext();

        stage.execute(validRequest(), context);

        assertThat(context.executionAttributes().getAttribute(InternalCoreExecutionAttribute.RESPONSE_RECEIVED_TIME))
            .isEqualTo(headerReceiptTime);
    }

    @Test
    void execute_whenRequestDoesNotSupportHeaderTiming_recordsCallCompletionTime() throws Exception {
        Instant startTime = Instant.parse("2026-01-02T03:04:00Z");
        Instant callCompletionTime = startTime.plusSeconds(30);
        AtomicReference<Instant> clockTime = new AtomicReference<>(startTime);
        stage = stageWithClock(clockTime);
        ExecutableHttpRequest executableRequest = mock(ExecutableHttpRequest.class);
        when(mockClient.prepareRequest(any())).thenReturn(executableRequest);
        when(executableRequest.call()).thenAnswer(invocation -> {
            clockTime.set(callCompletionTime);
            return HttpExecuteResponse.builder().response(SdkHttpFullResponse.builder().statusCode(200).build()).build();
        });
        RequestExecutionContext context = timingContext();

        stage.execute(validRequest(), context);

        assertThat(context.executionAttributes().getAttribute(InternalCoreExecutionAttribute.RESPONSE_RECEIVED_TIME))
            .isEqualTo(callCompletionTime);
    }

    @ParameterizedTest
    @MethodSource("contentLengthVerificationInputs")
    public void execute_testLengthChecking(String description,
                                           ContentStreamProvider provider,
                                           Long contentLength,
                                           boolean expectLengthAware) {
        SdkHttpFullRequest.Builder requestBuilder = SdkHttpFullRequest.builder()
                                                                      .method(SdkHttpMethod.PUT)
                                                          .host("mybucket.s3.us-west-2.amazonaws.com")
                                                          .protocol("https");

        if (provider != null) {
            requestBuilder.contentStreamProvider(provider);
        }

        if (contentLength != null) {
            requestBuilder.putHeader("Content-Length", String.valueOf(contentLength));
        }

        when(mockClient.prepareRequest(any()))
            .thenThrow(new RuntimeException("BOOM"));

        assertThatThrownBy(() -> stage.execute(requestBuilder.build(), createContext())).hasMessage("BOOM");

        ArgumentCaptor<HttpExecuteRequest> requestCaptor = ArgumentCaptor.forClass(HttpExecuteRequest.class);

        verify(mockClient).prepareRequest(requestCaptor.capture());

        HttpExecuteRequest capturedRequest = requestCaptor.getValue();

        if (provider != null) {
            InputStream requestContentStream = capturedRequest.contentStreamProvider().get().newStream();

            if (expectLengthAware) {
                assertThat(requestContentStream).isInstanceOf(LengthAwareInputStream.class);
            } else {
                assertThat(requestContentStream).isNotInstanceOf(LengthAwareInputStream.class);
            }
        } else {
            assertThat(capturedRequest.contentStreamProvider()).isEmpty();
        }
    }

    @Test
    public void execute_bodyWithoutContentLengthAndHeaderNameWithControlCharacters_logsOneEscapedLine() throws IOException {
        SdkHttpFullRequest request = SdkHttpFullRequest.builder()
                                                       .method(SdkHttpMethod.PUT)
                                                       .host("mybucket.s3.us-west-2.amazonaws.com")
                                                       .protocol("https")
                                                       .putHeader("x-amz-meta-a\r\nFORGED", "v")
                                                       .contentStreamProvider(() -> new ByteArrayInputStream(new byte[16]))
                                                       .build();
        when(mockClient.prepareRequest(any())).thenThrow(new RuntimeException("BOOM"));
        assertThatThrownBy(() -> stage.execute(request, createContext())).hasMessage("BOOM");
        ArgumentCaptor<HttpExecuteRequest> requestCaptor = ArgumentCaptor.forClass(HttpExecuteRequest.class);
        verify(mockClient).prepareRequest(requestCaptor.capture());

        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            requestCaptor.getValue().contentStreamProvider().get().newStream().close();

            assertThat(logCaptor.loggedEvents()).anySatisfy(event ->
                assertThat(event.getMessage().getFormattedMessage())
                    .contains("does not have a Content-Length header")
                    .contains("x-amz-meta-a\\r\\nFORGED")
                    .doesNotContain("\r", "\n"));
        }
    }

    private static Stream<Arguments> contentLengthVerificationInputs() {
        return Stream.of(
            Arguments.of(
                "Provider present, ContentLength present",
                (ContentStreamProvider) () -> new ByteArrayInputStream(new byte[16]),
                16L,
                true
            ),
            Arguments.of(
                "Provider present, ContentLength not present",
                (ContentStreamProvider) () -> new ByteArrayInputStream(new byte[16]),
                null,
                false
            ),
            Arguments.of(
                "Provider not present, ContentLength present",
                null,
                16L,
                false
            ),
            Arguments.of(
                "Provider not present, ContentLength not present",
                null,
                null,
                false
            )
        );
    }

    private static RequestExecutionContext createContext() {
        ExecutionContext executionContext = ExecutionContext.builder()
                                                            .executionAttributes(new ExecutionAttributes())
                                                            .build();

        RequestExecutionContext context = RequestExecutionContext.builder()
                                                                 .originalRequest(ValidSdkObjects.sdkRequest())
                                                                 .executionContext(executionContext)
                                                                 .build();

        context.apiCallAttemptTimeoutTracker(mock(TimeoutTracker.class));
        context.apiCallTimeoutTracker(mock(TimeoutTracker.class));

        return context;
    }

    private MakeHttpRequestStage stageWithClock(AtomicReference<Instant> clockTime) {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(invocation -> clockTime.get());
        SdkClientConfiguration config = SdkClientConfiguration.builder()
                                                              .option(SYNC_HTTP_CLIENT, mockClient)
                                                              .option(SdkInternalTestAdvancedClientOption.CLIENT_CLOCK, clock)
                                                              .build();
        return new MakeHttpRequestStage(HttpClientDependencies.builder().clientConfiguration(config).build());
    }

    private static RequestExecutionContext timingContext() {
        RequestExecutionContext context = createContext();
        context.attemptMetricCollector(MetricCollector.create("test"));
        return context;
    }

    private static SdkHttpFullRequest validRequest() {
        return SdkHttpFullRequest.builder()
                                 .method(SdkHttpMethod.GET)
                                 .host("example.com")
                                 .protocol("https")
                                 .build();
    }
}
