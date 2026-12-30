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
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static software.amazon.awssdk.core.client.config.SdkClientOption.API_CALL_ATTEMPT_TIMEOUT;
import static software.amazon.awssdk.core.client.config.SdkClientOption.ASYNC_HTTP_CLIENT;
import static software.amazon.awssdk.core.client.config.SdkClientOption.SCHEDULED_EXECUTOR_SERVICE;
import static software.amazon.awssdk.core.internal.util.AsyncResponseHandlerTestUtils.combinedAsyncResponseHandler;

import io.reactivex.Flowable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import software.amazon.awssdk.core.Response;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.client.config.SdkAdvancedAsyncClientOption;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.http.ExecutionContext;
import software.amazon.awssdk.core.http.NoopTestRequest;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.core.internal.InternalCoreExecutionAttribute;
import software.amazon.awssdk.core.internal.http.HttpClientDependencies;
import software.amazon.awssdk.core.internal.http.RequestExecutionContext;
import software.amazon.awssdk.core.internal.http.TransformingAsyncResponseHandler;
import software.amazon.awssdk.core.internal.http.timers.ClientExecutionAndRequestTimerTestUtils;
import software.amazon.awssdk.core.internal.util.AsyncResponseHandlerTestUtils;
import software.amazon.awssdk.http.Header;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.http.async.AsyncExecuteRequest;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.http.async.SdkAsyncHttpResponseHandler;
import software.amazon.awssdk.metrics.MetricCollector;
import software.amazon.awssdk.metrics.NoOpMetricCollector;
import software.amazon.awssdk.utils.CompletableFutureUtils;
import software.amazon.awssdk.utils.DateUtils;
import software.amazon.awssdk.utils.ThreadFactoryBuilder;
import utils.ValidSdkObjects;

@RunWith(MockitoJUnitRunner.class)
public class MakeAsyncHttpRequestStageTest {

    @Mock
    private SdkAsyncHttpClient sdkAsyncHttpClient;

    @Mock
    private ScheduledExecutorService timeoutExecutor;

    private CompletableFuture<Void> clientExecuteFuture = CompletableFuture.completedFuture(null);
    private CompletableFuture<Void> abortSignal;

    @Mock
    private ScheduledFuture future;

    private MakeAsyncHttpRequestStage stage;

    @Before
    public void setup() {
        abortSignal = new CompletableFuture<>();
        when(sdkAsyncHttpClient.execute(any())).thenReturn(clientExecuteFuture);
        when(timeoutExecutor.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenReturn(future);
    }

    @Test
    public void apiCallAttemptTimeoutEnabled_shouldInvokeExecutor() throws Exception {
        stage = new MakeAsyncHttpRequestStage<>(
            combinedAsyncResponseHandler(AsyncResponseHandlerTestUtils.noOpResponseHandler(),
                                         AsyncResponseHandlerTestUtils.noOpResponseHandler()),
            clientDependencies(Duration.ofMillis(1000)),
            abortSignal);

        CompletableFuture<SdkHttpFullRequest> requestFuture = CompletableFuture.completedFuture(
                ValidSdkObjects.sdkHttpFullRequest().build());
        stage.execute(requestFuture, requestContext());

        verify(timeoutExecutor, times(1)).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
    }

    @Test
    public void apiCallAttemptTimeoutNotEnabled_shouldNotInvokeExecutor() throws Exception {
        stage = new MakeAsyncHttpRequestStage<>(
            combinedAsyncResponseHandler(AsyncResponseHandlerTestUtils.noOpResponseHandler(),
                                         AsyncResponseHandlerTestUtils.noOpResponseHandler()),
            clientDependencies(null),
            abortSignal);

        CompletableFuture<SdkHttpFullRequest> requestFuture = CompletableFuture.completedFuture(
                ValidSdkObjects.sdkHttpFullRequest().build());

        stage.execute(requestFuture, requestContext());

        verify(timeoutExecutor, never()).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
    }

    @Test
    public void execute_abortSignalFails_abortsHttpRequestWithContext() throws Exception {
        clientExecuteFuture = new CompletableFuture<>();
        when(sdkAsyncHttpClient.execute(any())).thenReturn(clientExecuteFuture);
        stage = new MakeAsyncHttpRequestStage<>(
            combinedAsyncResponseHandler(AsyncResponseHandlerTestUtils.noOpResponseHandler(),
                                         AsyncResponseHandlerTestUtils.noOpResponseHandler()),
            clientDependencies(null),
            abortSignal);
        RuntimeException requestFailure = new RuntimeException("request failure");

        stage.execute(CompletableFuture.completedFuture(ValidSdkObjects.sdkHttpFullRequest().build()),
                      requestContext());
        abortSignal.completeExceptionally(requestFailure);

        assertThatThrownBy(clientExecuteFuture::join)
            .hasCauseExactlyInstanceOf(SdkClientException.class)
            .hasMessageContaining("request execution failed")
            .hasRootCause(requestFailure);
    }

    @Test
    public void execute_abortSignalCancelled_cancelsHttpRequest() throws Exception {
        clientExecuteFuture = new CompletableFuture<>();
        when(sdkAsyncHttpClient.execute(any())).thenReturn(clientExecuteFuture);
        stage = new MakeAsyncHttpRequestStage<>(
            combinedAsyncResponseHandler(AsyncResponseHandlerTestUtils.noOpResponseHandler(),
                                         AsyncResponseHandlerTestUtils.noOpResponseHandler()),
            clientDependencies(null),
            abortSignal);

        stage.execute(CompletableFuture.completedFuture(ValidSdkObjects.sdkHttpFullRequest().build()),
                      requestContext());
        abortSignal.cancel(true);

        assertThat(clientExecuteFuture.isCancelled()).isTrue();
    }

    @Test
    public void execute_abortSignalCancelledAfterResponseBodyReceived_doesNotCancelHttpRequest() {
        SdkAsyncHttpResponseHandler responseHandler = executeWithPendingHttpRequest();
        responseHandler.onHeaders(SdkHttpFullResponse.builder().statusCode(200).build());
        responseHandler.onStream(Flowable.just(ByteBuffer.wrap("body".getBytes(StandardCharsets.UTF_8))));

        abortSignal.cancel(true);

        assertThat(clientExecuteFuture).isNotDone();
    }

    @Test
    public void execute_abortSignalFailsWhileResponseBodyInProgress_abortsHttpRequest() {
        SdkAsyncHttpResponseHandler responseHandler = executeWithPendingHttpRequest();
        responseHandler.onHeaders(SdkHttpFullResponse.builder().statusCode(200).build());
        responseHandler.onStream(Flowable.just(ByteBuffer.wrap("partial body".getBytes(StandardCharsets.UTF_8)))
                                         .concatWith(Flowable.never()));
        RuntimeException requestFailure = new RuntimeException("request failure");

        abortSignal.completeExceptionally(requestFailure);

        assertThat(clientExecuteFuture).isCompletedExceptionally();
        assertThatThrownBy(clientExecuteFuture::join)
            .hasCauseExactlyInstanceOf(SdkClientException.class)
            .hasMessageContaining("request execution failed")
            .hasRootCause(requestFailure);
    }

    @Test
    public void testExecute_contextContainsMetricCollector_addsChildToExecuteRequest() {
        stage = new MakeAsyncHttpRequestStage<>(
                combinedAsyncResponseHandler(AsyncResponseHandlerTestUtils.noOpResponseHandler(),
                        AsyncResponseHandlerTestUtils.noOpResponseHandler()),
                clientDependencies(null),
                abortSignal);

        SdkHttpFullRequest sdkHttpRequest = SdkHttpFullRequest.builder()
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

        CompletableFuture<SdkHttpFullRequest> requestFuture = CompletableFuture.completedFuture(sdkHttpRequest);

        try {
            stage.execute(requestFuture, context);
        } catch (Exception e) {
            e.printStackTrace();
            // ignored, don't really care about successful execution of the stage in this case
        } finally {
            ArgumentCaptor<AsyncExecuteRequest> httpRequestCaptor = ArgumentCaptor.forClass(AsyncExecuteRequest.class);

            verify(mockCollector).createChild(eq("HttpClient"));
            verify(sdkAsyncHttpClient).execute(httpRequestCaptor.capture());
            assertThat(httpRequestCaptor.getValue().metricCollector()).contains(childCollector);
        }
    }

    @Test
    public void execute_handlerFutureCompletedNormally_futureCompletionExecutorRejectsWhenCompleteAsync_futureCompletedSynchronously() {
        ExecutorService mockExecutor = mock(ExecutorService.class);
        doThrow(new RejectedExecutionException("Busy")).when(mockExecutor).execute(any(Runnable.class));

        SdkClientConfiguration config =
            SdkClientConfiguration.builder()
                .option(SdkAdvancedAsyncClientOption.FUTURE_COMPLETION_EXECUTOR, mockExecutor)
                .option(ASYNC_HTTP_CLIENT, sdkAsyncHttpClient)
                .build();
        HttpClientDependencies dependencies = HttpClientDependencies.builder().clientConfiguration(config).build();

        TransformingAsyncResponseHandler mockHandler = mock(TransformingAsyncResponseHandler.class);
        CompletableFuture prepareFuture = new CompletableFuture();
        when(mockHandler.prepare()).thenReturn(prepareFuture);

        stage = new MakeAsyncHttpRequestStage<>(mockHandler, dependencies, abortSignal);

        CompletableFuture<SdkHttpFullRequest> requestFuture = CompletableFuture.completedFuture(
            ValidSdkObjects.sdkHttpFullRequest().build());

        CompletableFuture executeFuture = stage.execute(requestFuture, requestContext());

        long testThreadId = Thread.currentThread().getId();
        CompletableFuture afterWhenComplete =
            executeFuture.whenComplete((r, t) -> assertThat(Thread.currentThread().getId()).isEqualTo(testThreadId));

        prepareFuture.complete(null);

        afterWhenComplete.join();

        verify(mockExecutor).execute(any(Runnable.class));
    }

    @Test
    public void execute_handlerFutureCompletedExceptionally_doesNotAttemptSynchronousComplete() {
        String threadNamePrefix = "async-handle-test";
        ExecutorService mockExecutor = Executors.newSingleThreadExecutor(
            new ThreadFactoryBuilder().threadNamePrefix(threadNamePrefix).build());

        SdkClientConfiguration config =
            SdkClientConfiguration.builder()
                                  .option(SdkAdvancedAsyncClientOption.FUTURE_COMPLETION_EXECUTOR, mockExecutor)
                                  .option(ASYNC_HTTP_CLIENT, sdkAsyncHttpClient)
                                  .build();
        HttpClientDependencies dependencies = HttpClientDependencies.builder().clientConfiguration(config).build();

        TransformingAsyncResponseHandler mockHandler = mock(TransformingAsyncResponseHandler.class);
        CompletableFuture prepareFuture = spy(new CompletableFuture());
        when(mockHandler.prepare()).thenReturn(prepareFuture);

        stage = new MakeAsyncHttpRequestStage<>(mockHandler, dependencies, abortSignal);

        CompletableFuture<SdkHttpFullRequest> requestFuture = CompletableFuture.completedFuture(
            ValidSdkObjects.sdkHttpFullRequest().build());

        CompletableFuture executeFuture = stage.execute(requestFuture, requestContext());

        try {
            CompletableFuture afterHandle =
                executeFuture.handle((r, t) -> assertThat(Thread.currentThread().getName()).startsWith(threadNamePrefix));

            prepareFuture.completeExceptionally(new RuntimeException("parse error"));

            afterHandle.join();

            assertThatThrownBy(executeFuture::join)
                .hasCauseInstanceOf(RuntimeException.class)
                .hasMessageContaining("parse error");

            verify(prepareFuture, times(0)).whenComplete(any());
        } finally {
            mockExecutor.shutdown();
        }
    }

    @Test
    public void execute_requestHasTransferEncodingHeader_doesNotAddContentLength() {
        stage = new MakeAsyncHttpRequestStage<>(
            combinedAsyncResponseHandler(AsyncResponseHandlerTestUtils.noOpResponseHandler(),
                                         AsyncResponseHandlerTestUtils.noOpResponseHandler()),
            clientDependencies(null),
            abortSignal);

        SdkHttpFullRequest sdkHttpRequest = SdkHttpFullRequest.builder()
                .method(SdkHttpMethod.POST)
                .host("service.us-east-1.amazonaws.com")
                .protocol("https")
                .putHeader(Header.TRANSFER_ENCODING, "chunked")
                .build();

        AsyncRequestBody requestBody = AsyncRequestBody.fromString("hello world");

        ExecutionContext executionContext = ExecutionContext.builder()
                .executionAttributes(new ExecutionAttributes())
                .build();

        RequestExecutionContext context = RequestExecutionContext.builder()
                .originalRequest(ValidSdkObjects.sdkRequest())
                .executionContext(executionContext)
                .requestProvider(requestBody)
                .build();

        CompletableFuture<SdkHttpFullRequest> requestFuture = CompletableFuture.completedFuture(sdkHttpRequest);

        try {
            stage.execute(requestFuture, context);
        } catch (Exception e) {
            // ignored, we only care about the request sent to the HTTP client
        } finally {
            ArgumentCaptor<AsyncExecuteRequest> httpRequestCaptor = ArgumentCaptor.forClass(AsyncExecuteRequest.class);
            verify(sdkAsyncHttpClient).execute(httpRequestCaptor.capture());

            SdkHttpFullRequest capturedRequest = (SdkHttpFullRequest) httpRequestCaptor.getValue().request();
            assertThat(capturedRequest.firstMatchingHeader(Header.CONTENT_LENGTH)).isNotPresent();
            assertThat(capturedRequest.firstMatchingHeader(Header.TRANSFER_ENCODING)).hasValue("chunked");
        }
    }

    @Test
    public void execute_whenAttemptFailed_shouldIgnoreLaterResponseFromAttempt() {
        CompletableFuture<Response<Object>> preparedFuture = new CompletableFuture<>();
        TransformingAsyncResponseHandler<Response<Object>> responseHandler = mockResponseHandler(preparedFuture);
        CompletableFuture<Response<Object>> result = executeOnce(responseHandler);
        SdkAsyncHttpResponseHandler attempt = capturedResponseHandler(1);

        preparedFuture.completeExceptionally(new IOException("Attempt failed"));
        assertThat(result).isCompletedExceptionally();
        attempt.onHeaders(SdkHttpFullResponse.builder().statusCode(200).build());
        attempt.onStream(Flowable.empty());

        verify(responseHandler, never()).onHeaders(any());
        verify(responseHandler, never()).onStream(any());
    }

    @Test
    public void execute_whenAttemptFailed_shouldDeliverLaterErrorFromAttempt() {
        CompletableFuture<Response<Object>> preparedFuture = new CompletableFuture<>();
        TransformingAsyncResponseHandler<Response<Object>> responseHandler = mockResponseHandler(preparedFuture);
        CompletableFuture<Response<Object>> result = executeOnce(responseHandler);
        SdkAsyncHttpResponseHandler attempt = capturedResponseHandler(1);

        preparedFuture.completeExceptionally(new IOException("Attempt timed out"));
        assertThat(result).isCompletedExceptionally();
        IOException cancelError = new IOException("Request cancelled");
        attempt.onError(cancelError);

        verify(responseHandler).onError(cancelError);
    }

    @Test
    public void execute_whenNewerAttemptStarted_shouldIgnoreLaterErrorFromEarlierAttempt() {
        CompletableFuture<Response<Object>> attempt1Future = new CompletableFuture<>();
        TransformingAsyncResponseHandler<Response<Object>> responseHandler = mockResponseHandler(attempt1Future);
        CompletableFuture<Response<Object>> attempt1Result = executeOnce(responseHandler);
        SdkAsyncHttpResponseHandler attempt1 = capturedResponseHandler(1);
        attempt1Future.completeExceptionally(new IOException("Attempt timed out"));
        assertThat(attempt1Result).isCompletedExceptionally();

        when(responseHandler.prepare()).thenReturn(new CompletableFuture<>());
        executeAgain();
        attempt1.onError(new IOException("Request cancelled"));

        verify(responseHandler, never()).onError(any());
    }

    @Test
    public void execute_whenAttemptSucceeded_shouldDeliverLaterErrorFromAttempt() {
        CompletableFuture<Response<Object>> preparedFuture = new CompletableFuture<>();
        TransformingAsyncResponseHandler<Response<Object>> responseHandler = mockResponseHandler(preparedFuture);
        CompletableFuture<Response<Object>> result = executeOnce(responseHandler);
        SdkAsyncHttpResponseHandler attempt = capturedResponseHandler(1);

        preparedFuture.complete(Response.<Object>builder().isSuccess(true).build());
        assertThat(result).isCompleted();
        IOException bodyError = new IOException("Response body failed after the response was returned");
        attempt.onError(bodyError);

        verify(responseHandler).onError(bodyError);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void execute_whenLiveAttemptReceivesHeaders_updatesSkewBeforeDelegating() {
        Instant requestSentTime = Instant.parse("2026-11-24T00:00:00Z");
        Instant responseReceivedTime = requestSentTime.plus(Duration.ofMinutes(2));
        Supplier<Instant> currentTime = mock(Supplier.class);
        when(currentTime.get()).thenReturn(requestSentTime, responseReceivedTime);
        HttpClientDependencies dependencies =
            HttpClientDependencies.builder().clientConfiguration(clientConfiguration(null)).build();
        RequestExecutionContext context = requestContext();
        context.attemptMetricCollector(NoOpMetricCollector.create());
        TransformingAsyncResponseHandler<Response<Object>> responseHandler = mockResponseHandler(new CompletableFuture<>());
        doAnswer(invocation -> {
            assertThat(context.executionAttributes()
                              .getAttribute(InternalCoreExecutionAttribute.RESPONSE_CLOCK_SKEW))
                .isEqualTo(Duration.ofMinutes(5));
            return null;
        }).when(responseHandler).onHeaders(any());
        stage = new MakeAsyncHttpRequestStage<>(responseHandler, dependencies, abortSignal, currentTime);

        stage.execute(CompletableFuture.completedFuture(ValidSdkObjects.sdkHttpFullRequest().build()), context);
        SdkAsyncHttpResponseHandler httpResponseHandler = capturedResponseHandler(1);
        httpResponseHandler.onHeaders(responseWithDate(responseReceivedTime.minus(Duration.ofMinutes(5))));

        assertThat(context.executionAttributes()
                          .getAttribute(InternalCoreExecutionAttribute.RESPONSE_CLOCK_SKEW))
            .isEqualTo(Duration.ofMinutes(5));
        verify(currentTime, times(2)).get();
        verify(responseHandler).onHeaders(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void execute_whenEarlierAttemptReceivesLateHeaders_dropsHeadersWithoutSamplingClockOrChangingSkew() {
        Instant firstRequestTime = Instant.parse("2026-11-24T00:00:00Z");
        Instant secondRequestTime = firstRequestTime.plus(Duration.ofMinutes(10));
        Instant secondResponseTime = secondRequestTime.plus(Duration.ofMinutes(2));
        Supplier<Instant> currentTime = mock(Supplier.class);
        when(currentTime.get()).thenReturn(firstRequestTime, secondRequestTime, secondResponseTime);
        HttpClientDependencies dependencies =
            HttpClientDependencies.builder().clientConfiguration(clientConfiguration(null)).build();
        Duration initialClientOffset = dependencies.timeOffset();
        RequestExecutionContext context = requestContext();
        context.attemptMetricCollector(NoOpMetricCollector.create());
        Duration previousCandidate = Duration.ofMinutes(1);
        context.executionAttributes().putAttribute(InternalCoreExecutionAttribute.RESPONSE_CLOCK_SKEW,
                                                   previousCandidate);
        TransformingAsyncResponseHandler<Response<Object>> responseHandler = mock(TransformingAsyncResponseHandler.class);
        when(responseHandler.prepare()).thenReturn(new CompletableFuture<>(), new CompletableFuture<>());
        stage = new MakeAsyncHttpRequestStage<>(responseHandler, dependencies, abortSignal, currentTime);
        CompletableFuture<SdkHttpFullRequest> request =
            CompletableFuture.completedFuture(ValidSdkObjects.sdkHttpFullRequest().build());

        stage.execute(request, context);
        stage.execute(request, context);
        ArgumentCaptor<AsyncExecuteRequest> requestCaptor = ArgumentCaptor.forClass(AsyncExecuteRequest.class);
        verify(sdkAsyncHttpClient, times(2)).execute(requestCaptor.capture());
        List<AsyncExecuteRequest> requests = requestCaptor.getAllValues();

        requests.get(0).responseHandler().onHeaders(responseWithDate(firstRequestTime));

        verify(currentTime, times(2)).get();
        assertThat(context.executionAttributes()
                          .getAttribute(InternalCoreExecutionAttribute.RESPONSE_CLOCK_SKEW))
            .isEqualTo(previousCandidate);
        assertThat(dependencies.timeOffset()).isEqualTo(initialClientOffset);

        requests.get(1).responseHandler()
                .onHeaders(responseWithDate(secondResponseTime.minus(Duration.ofMinutes(5))));

        verify(currentTime, times(3)).get();
        assertThat(context.executionAttributes()
                          .getAttribute(InternalCoreExecutionAttribute.RESPONSE_CLOCK_SKEW))
            .isEqualTo(Duration.ofMinutes(5));
        assertThat(dependencies.timeOffset()).isEqualTo(Duration.ofMinutes(5));
    }

    @SuppressWarnings("unchecked")
    private static TransformingAsyncResponseHandler<Response<Object>> mockResponseHandler(
        CompletableFuture<Response<Object>> preparedFuture) {
        TransformingAsyncResponseHandler<Response<Object>> responseHandler = mock(TransformingAsyncResponseHandler.class);
        when(responseHandler.prepare()).thenReturn(preparedFuture);
        return responseHandler;
    }

    private CompletableFuture<Response<Object>> executeOnce(TransformingAsyncResponseHandler<Response<Object>> responseHandler) {
        stage = new MakeAsyncHttpRequestStage<>(responseHandler, clientDependencies(null), abortSignal);
        return executeAgain();
    }

    private CompletableFuture<Response<Object>> executeAgain() {
        RequestExecutionContext context = requestContext();
        context.attemptMetricCollector(NoOpMetricCollector.create());
        context.executionAttributes().putAttribute(SdkInternalExecutionAttribute.RESPONSE_BYTES_READ, new AtomicLong());
        return stage.execute(CompletableFuture.completedFuture(ValidSdkObjects.sdkHttpFullRequest().build()), context);
    }

    private SdkAsyncHttpResponseHandler capturedResponseHandler(int attemptNumber) {
        ArgumentCaptor<AsyncExecuteRequest> executeRequest = ArgumentCaptor.forClass(AsyncExecuteRequest.class);
        verify(sdkAsyncHttpClient, times(attemptNumber)).execute(executeRequest.capture());
        return executeRequest.getAllValues().get(attemptNumber - 1).responseHandler();
    }

    private HttpClientDependencies clientDependencies(Duration timeout) {
        return HttpClientDependencies.builder()
                                     .clientConfiguration(clientConfiguration(timeout))
                                     .build();
    }

    private SdkClientConfiguration clientConfiguration(Duration timeout) {
        return SdkClientConfiguration.builder()
                                     .option(SdkAdvancedAsyncClientOption.FUTURE_COMPLETION_EXECUTOR, Runnable::run)
                                     .option(ASYNC_HTTP_CLIENT, sdkAsyncHttpClient)
                                     .option(SCHEDULED_EXECUTOR_SERVICE, timeoutExecutor)
                                     .option(API_CALL_ATTEMPT_TIMEOUT, timeout)
                                     .build();
    }

    private RequestExecutionContext requestContext() {
        ExecutionContext executionContext = ClientExecutionAndRequestTimerTestUtils.executionContext(ValidSdkObjects.sdkHttpFullRequest().build());
        return RequestExecutionContext.builder()
                                      .executionContext(executionContext)
                                      .originalRequest(NoopTestRequest.builder().build())
                                      .build();
    }

    private SdkAsyncHttpResponseHandler executeWithPendingHttpRequest() {
        clientExecuteFuture = new CompletableFuture<>();
        when(sdkAsyncHttpClient.execute(any())).thenReturn(clientExecuteFuture);
        stage = new MakeAsyncHttpRequestStage<>(
            combinedAsyncResponseHandler(AsyncResponseHandlerTestUtils.noOpResponseHandler(),
                                         AsyncResponseHandlerTestUtils.noOpResponseHandler()),
            clientDependencies(null),
            abortSignal);
        RequestExecutionContext context = requestContext();
        context.attemptMetricCollector(NoOpMetricCollector.create());
        context.executionAttributes().putAttribute(SdkInternalExecutionAttribute.RESPONSE_BYTES_READ, new AtomicLong());

        stage.execute(CompletableFuture.completedFuture(ValidSdkObjects.sdkHttpFullRequest().build()), context);

        ArgumentCaptor<AsyncExecuteRequest> executeRequest = ArgumentCaptor.forClass(AsyncExecuteRequest.class);
        verify(sdkAsyncHttpClient).execute(executeRequest.capture());
        return executeRequest.getValue().responseHandler();
    }

    private static SdkHttpResponse responseWithDate(Instant date) {
        return SdkHttpResponse.builder()
                              .putHeader("Date", DateUtils.formatRfc822Date(date))
                              .build();
    }
}
