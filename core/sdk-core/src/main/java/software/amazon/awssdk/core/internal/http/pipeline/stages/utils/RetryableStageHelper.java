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

import static software.amazon.awssdk.core.internal.InternalCoreExecutionAttribute.EXECUTION_ATTEMPT;
import static software.amazon.awssdk.core.internal.InternalCoreExecutionAttribute.RETRY_TOKEN;
import static software.amazon.awssdk.core.metrics.CoreMetric.RETRY_COUNT;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.core.Response;
import software.amazon.awssdk.core.SdkStandardLogger;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.interceptor.ExecutionAttribute;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.core.internal.http.HttpClientDependencies;
import software.amazon.awssdk.core.internal.http.RequestExecutionContext;
import software.amazon.awssdk.core.internal.retry.ClockSkewAdjuster;
import software.amazon.awssdk.core.internal.retry.RetryPolicyAdapter;
import software.amazon.awssdk.core.retry.RetryPolicy;
import software.amazon.awssdk.core.retry.RetryPolicyContext;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.retries.AdaptiveRetryStrategy;
import software.amazon.awssdk.retries.api.AcquireInitialTokenRequest;
import software.amazon.awssdk.retries.api.AcquireInitialTokenResponse;
import software.amazon.awssdk.retries.api.RecordSuccessRequest;
import software.amazon.awssdk.retries.api.RefreshRetryTokenRequest;
import software.amazon.awssdk.retries.api.RefreshRetryTokenResponse;
import software.amazon.awssdk.retries.api.RetryStrategy;
import software.amazon.awssdk.retries.api.RetryToken;
import software.amazon.awssdk.retries.api.TokenAcquisitionFailedException;
import software.amazon.awssdk.retries.internal.DefaultAwareRetryStrategy;
import software.amazon.awssdk.utils.Either;
import software.amazon.awssdk.utils.LogSanitizer;

/**
 * Contains the logic shared by {@link RetryableStage} and {@link AsyncRetryableStage} when querying and interacting with a
 * {@link RetryStrategy}.
 */
@SdkInternalApi
public final class RetryableStageHelper {
    public static final String SDK_RETRY_INFO_HEADER = "amz-sdk-request";
    public static final ExecutionAttribute<Duration> LAST_BACKOFF_DELAY_DURATION =
        new ExecutionAttribute<>("LastBackoffDuration");
    private static final String RETRY_TOKEN_SCOPE = "GLOBAL";

    private final SdkHttpFullRequest request;
    private final boolean isLongPollingOperation;
    private final String operationName;
    private final RequestExecutionContext context;
    private RetryPolicyAdapter retryPolicyAdapter;
    private final RetryStrategy retryStrategy;
    private final HttpClientDependencies dependencies;
    private final List<String> exceptionMessageHistory = new ArrayList<>();
    private int attemptNumber = 0;
    private SdkHttpResponse lastResponse;
    private SdkException lastException;


    public RetryableStageHelper(SdkHttpFullRequest request,
                                RequestExecutionContext context,
                                HttpClientDependencies dependencies) {
        this.request = request;
        this.context = context;
        this.isLongPollingOperation = isLongPollingOperation(this.context);
        this.operationName = context.executionAttributes().getAttribute(SdkExecutionAttribute.OPERATION_NAME);
        RetryPolicy retryPolicy = dependencies.clientConfiguration().option(SdkClientOption.RETRY_POLICY);
        RetryStrategy retryStrategy = dependencies.clientConfiguration().option(SdkClientOption.RETRY_STRATEGY);
        if (retryPolicy != null) {
            retryPolicyAdapter = RetryPolicyAdapter.builder()
                                                   .retryPolicy(retryPolicy)
                                                   .build();
        } else if (retryStrategy instanceof RetryPolicyAdapter) {
            retryPolicyAdapter = (RetryPolicyAdapter) retryStrategy;
        }
        this.retryStrategy = retryStrategy;
        this.dependencies = dependencies;
    }

    /**
     * Returns true if the retry strategy in use for this request takes its suggested delay from the legacy headers: the sync
     * stage reads the 'Retry-After' header, in seconds, and the async stage passes no suggested delay. Only a strategy that
     * follows retry behavior 2.1 (see {@link DefaultAwareRetryStrategy#usesRetryBehavior21()}) takes its suggested delay from
     * the 'x-amz-retry-after' header, in milliseconds. A {@link RetryPolicy}, a {@code LegacyRetryStrategy}, a strategy built
     * without retry behavior 2.1, and a strategy that is not a {@link DefaultAwareRetryStrategy} use the legacy headers.
     */
    public boolean usesLegacyRetryAfterHeaders() {
        if (retryPolicyAdapter != null) {
            return true;
        }
        return !(retryStrategy instanceof DefaultAwareRetryStrategy)
               || !((DefaultAwareRetryStrategy) retryStrategy).usesRetryBehavior21();
    }

    /**
     * Invoke when starting a request attempt, before querying the retry policy.
     */
    public void startingAttempt() {
        ++attemptNumber;
        context.executionAttributes().putAttribute(EXECUTION_ATTEMPT, attemptNumber);
    }

    /**
     * Invoke after {@link #startingAttempt()} and before executing the attempt. Identity is only re-resolved on retry attempts.
     * The first attempt uses the identity resolved when the auth scheme was selected.
     */
    public void resolveIdentityForAttempt() {
        if (isInitialAttempt()) {
            return;
        }
        IdentityResolutionHelper.reResolveIdentityForRetry(context.executionAttributes());
    }

    /**
     * Invoke when starting the first attempt. This method will acquire the initial token and store it as an execution attribute.
     * This method returns a delay that the caller have to wait before attempting the first request. If this method returns
     * {@link Duration#ZERO} if the calling code does not have to wait. As of today the only strategy that might return a non-zero
     * value is {@link AdaptiveRetryStrategy}.
     */
    public Duration acquireInitialToken() {
        AcquireInitialTokenResponse result = doBlockAcquireInitialToken();
        context.executionAttributes().putAttribute(RETRY_TOKEN, result.token());
        context.executionAttributes().putAttribute(LAST_BACKOFF_DELAY_DURATION, result.delay());
        return result.delay();
    }

    private AcquireInitialTokenResponse doBlockAcquireInitialToken() {
        AcquireInitialTokenRequest acquireRequest = AcquireInitialTokenRequest.create(RETRY_TOKEN_SCOPE);

        return retryStrategy().acquireInitialToken(acquireRequest);
    }

    public CompletableFuture<Duration> acquireInitialTokenAsync() {
        AcquireInitialTokenRequest acquireRequest = AcquireInitialTokenRequest.create(RETRY_TOKEN_SCOPE);

        return retryStrategy().acquireInitialTokenAsync(acquireRequest).whenComplete(
                                  (result, t) -> {
                                      if (t != null) {
                                          return;
                                      }

                                      context.executionAttributes().putAttribute(RETRY_TOKEN, result.token());
                                      context.executionAttributes().putAttribute(LAST_BACKOFF_DELAY_DURATION, result.delay());
                                  })
                              .thenApply(AcquireInitialTokenResponse::delay);
    }

    /**
     * Notify the retry strategy that the request attempt succeeded.
     */
    public void recordAttemptSucceeded() {
        RetryToken retryToken = context.executionAttributes().getAttribute(RETRY_TOKEN);
        RecordSuccessRequest recordSuccessRequest = RecordSuccessRequest.create(retryToken);
        retryStrategy().recordSuccess(recordSuccessRequest);
        context.executionContext().metricCollector().reportMetric(RETRY_COUNT, retriesAttemptedSoFar());
    }

    /**
     * Invoked after a failed attempt and before retrying. The returned {@link Either} will have its <b>left</b> be populated
     * if the refresh is successful. The <b>right</b> is populated if the refresh is unsuccessful. In either case, the calling
     * code is expected to wait the delay represented in the duration before retrying the request or exiting the retry loop.
     *
     * @param suggestedDelay A suggested delay, presumably coming from the server response. The response when present will be at
     *                       least this amount.
     * @return An optional time to wait, regardless of whether the refresh is successful. If the left value is present, the
     * retry strategy allowed the retry. If the right value is present the retry strategy disallowed the retry and the calling
     * code should not retry.
     */
    public Either<Duration, Duration> tryRefreshToken(Duration suggestedDelay) {
        // Invalidate cached credentials if this failure is an auth error, before the retry strategy evaluates.
        // Not awaited: invalidation is best-effort and must not delay or block the retry path.
        AuthErrorInvalidationHelper.invalidateIfAuthError(this.lastException, context);

        RetryToken retryToken;
        Duration attemptDelay;
        try {
            RefreshRetryTokenResponse tryRefreshResult = doBlockingRefreshRetryToken(suggestedDelay);
            attemptDelay = tryRefreshResult.delay();
            retryToken = tryRefreshResult.token();
        } catch (TokenAcquisitionFailedException e) {
            context.executionAttributes().putAttribute(RETRY_TOKEN, e.token());
            Optional<Duration> acquireFailureDelay = e.delay();
            if (acquireFailureDelay.isPresent()) {
                Duration acquireDelay = acquireFailureDelay.get();
                context.executionAttributes().putAttribute(LAST_BACKOFF_DELAY_DURATION, acquireDelay);
                return Either.right(acquireDelay);
            }
            return Either.right(Duration.ZERO);
        }
        Duration acquireSuccessDelay = attemptDelay;
        context.executionAttributes().putAttribute(RETRY_TOKEN, retryToken);
        context.executionAttributes().putAttribute(LAST_BACKOFF_DELAY_DURATION, acquireSuccessDelay);
        return Either.left(acquireSuccessDelay);
    }

    private RefreshRetryTokenResponse doBlockingRefreshRetryToken(Duration suggestedDelay) {
        RetryToken retryToken = context.executionAttributes().getAttribute(RETRY_TOKEN);

        RefreshRetryTokenRequest refreshRequest = RefreshRetryTokenRequest.builder()
                                                                          .failure(this.lastException)
                                                                          .token(retryToken)
                                                                          .isLongPolling(isLongPollingOperation)
                                                                          .operationName(operationName)
                                                                          .suggestedDelay(suggestedDelay)
                                                                          .build();

        return retryStrategy().refreshRetryToken(refreshRequest);
    }

    public CompletableFuture<Either<Duration, Duration>> tryRefreshTokenAsync(Duration suggestedDelay) {
        // Invalidate cached credentials if this failure is an auth error, before the retry strategy evaluates.
        // Not awaited: invalidation is best-effort and must not delay or block the retry path.
        AuthErrorInvalidationHelper.invalidateIfAuthError(this.lastException, context);

        CompletableFuture<Either<Duration, Duration>> cf = new CompletableFuture<>();

        RetryToken retryToken = context.executionAttributes().getAttribute(RETRY_TOKEN);

        RefreshRetryTokenRequest refreshRequest = RefreshRetryTokenRequest.builder()
                                                                          .failure(this.lastException)
                                                                          .token(retryToken)
                                                                          .isLongPolling(isLongPollingOperation)
                                                                          .operationName(operationName)
                                                                          .suggestedDelay(suggestedDelay)
                                                                          .build();

        retryStrategy().refreshRetryTokenAsync(refreshRequest).whenComplete((r, t) -> {
            if (t != null) {
                Throwable cause = t instanceof CompletionException ? t.getCause() : t;
                if (cause instanceof TokenAcquisitionFailedException) {
                    TokenAcquisitionFailedException e = (TokenAcquisitionFailedException) cause;

                    context.executionAttributes().putAttribute(RETRY_TOKEN, e.token());
                    Optional<Duration> acquireFailureDelay = e.delay();
                    if (acquireFailureDelay.isPresent()) {
                        Duration acquireDelay = acquireFailureDelay.get();
                        context.executionAttributes().putAttribute(LAST_BACKOFF_DELAY_DURATION, acquireDelay);
                        cf.complete(Either.right(acquireDelay));
                        return;
                    }
                    cf.complete(Either.right(Duration.ZERO));
                } else {
                    cf.completeExceptionally(t);
                }
                return;
            }

            Duration acquireSuccessDelay = r.delay();
            context.executionAttributes().putAttribute(RETRY_TOKEN, r.token());
            context.executionAttributes().putAttribute(LAST_BACKOFF_DELAY_DURATION, acquireSuccessDelay);
            cf.complete(Either.left(acquireSuccessDelay));
        });

        return cf;
    }

    /**
     * Return the exception that should be thrown, because the retry strategy did not allow the request to be retried.
     */
    public SdkException retryPolicyDisallowedRetryException() {
        context.executionContext().metricCollector().reportMetric(RETRY_COUNT, retriesAttemptedSoFar());
        for (int i = 0; i < exceptionMessageHistory.size() - 1; i++) {
            SdkClientException pastException =
                SdkClientException.builder()
                                  .message("Request attempt " + (i + 1) + " failure: " + exceptionMessageHistory.get(i))
                                  .writableStackTrace(false)
                                  .build();
            lastException.addSuppressed(pastException);
        }
        SdkException newException = lastException.toBuilder().numAttempts(retriesAttemptedSoFar() + 1).build();
        for (Throwable suppressed : lastException.getSuppressed()) {
            newException.addSuppressed(suppressed);
        }
        return newException;
    }

    /**
     * Log a message to the user at the debug level to indicate how long we will wait before retrying the request.
     */
    public void logBackingOff(Duration backoffDelay) {
        if (SdkStandardLogger.REQUEST_LOGGER.logger().isDebugEnabled()) {
            SdkStandardLogger.REQUEST_LOGGER.debug(() -> "Retryable error detected. Will retry in " +
                                                         backoffDelay.toMillis() + "ms. Request attempt number " +
                                                         attemptNumber, LogSanitizer.sanitize(lastException));
        }
    }

    public void logAcquireFailureBackingOff(Duration acquireFailureBackoffDelay) {
        if (SdkStandardLogger.REQUEST_LOGGER.logger().isDebugEnabled()) {
            SdkStandardLogger.REQUEST_LOGGER.debug(() -> "Unable to acquire sufficient retry quota to retry. Will cease retrying "
                                                         + "in " + acquireFailureBackoffDelay.toMillis()
                                                         + "ms. Request attempt number " + attemptNumber,
                                                   LogSanitizer.sanitize(lastException));
        }
    }

    /**
     * Retrieve the request to send to the service, including any detailed retry information headers.
     */
    public SdkHttpFullRequest requestToSend() {
        return request.toBuilder()
                      .putHeader(SDK_RETRY_INFO_HEADER, "attempt=" + attemptNumber
                                                        + "; max=" + retryStrategy().maxAttempts())
                      .build();
    }

    /**
     * Log a message to the user at the debug level to indicate that we are sending the request to the service.
     */
    public void logSendingRequest() {
        SdkStandardLogger.REQUEST_LOGGER.debug(() -> LogSanitizer.escapeControlCharacters(
            (isInitialAttempt() ? "Sending" : "Retrying") + " Request: " + request));
    }

    /**
     * Adjust the client-side clock skew if the provided response indicates that there is a large skew between the client and
     * service. This will allow a retried request to be signed with what is likely to be a more accurate time.
     */
    public void adjustClockIfClockSkew(Response<?> response) {
        ClockSkewAdjuster clockSkewAdjuster = dependencies.clockSkewAdjuster();
        if (!response.isSuccess() && clockSkewAdjuster.shouldAdjust(response.exception())) {
            dependencies.updateTimeOffset(clockSkewAdjuster.getAdjustmentInSeconds(response.httpResponse()));
        }
    }

    /**
     * Retrieve the last call failure exception encountered by this execution, updated whenever {@link #setLastException} is
     * invoked.
     */
    public SdkException getLastException() {
        return lastException;
    }

    /**
     * Update the {@link #getLastException()} value for this helper. This will be used to determine whether the request should be
     * retried.
     */
    public void setLastException(Throwable lastException) {
        if (lastException instanceof CompletionException) {
            setLastException(lastException.getCause());
        } else if (lastException instanceof SdkException) {
            this.lastException = (SdkException) lastException;
            exceptionMessageHistory.add(this.lastException.getMessage());
        } else {
            this.lastException = SdkClientException.create("Unable to execute HTTP request: " + lastException.getMessage(),
                                                           lastException);
            exceptionMessageHistory.add(this.lastException.getMessage());
        }
    }

    /**
     * Set the last HTTP response returned by the service. This will be used to determine whether the request should be retried.
     */
    public void setLastResponse(SdkHttpResponse lastResponse) {
        this.lastResponse = lastResponse;
    }

    public SdkHttpResponse getLastResponse() {
        return lastResponse;
    }

    /**
     * Returns true if this is the first attempt.
     */
    private boolean isInitialAttempt() {
        return attemptNumber == 1;
    }

    /**
     * Retrieve the current attempt number, updated whenever {@link #startingAttempt()} is invoked.
     */
    public int getAttemptNumber() {
        return attemptNumber;
    }

    /**
     * Retrieve the number of retries sent so far in the request execution.
     */
    private int retriesAttemptedSoFar() {
        return Math.max(0, attemptNumber - 1);
    }

    /**
     * Returns the {@link RetryStrategy} to be used by this class. If there's a client configured retry-policy then an adapter to
     * wrap it is returned. This allows this code to be backwards compatible with previously configured retry-policies by the
     * calling code.
     */
    private RetryStrategy retryStrategy() {
        if (retryPolicyAdapter != null) {
            if (retryPolicyAdapter.isInitialized()) {
                retryPolicyAdapter = retryPolicyAdapter.toBuilder()
                                                       .retryPolicyContext(retryPolicyContext())
                                                       .build();
            } else {
                retryPolicyAdapter = retryPolicyAdapter.toBuilder()
                                                       .initialize(retryPolicyContext())
                                                       .build();
            }
            return retryPolicyAdapter;
        }
        return retryStrategy;
    }

    /**
     * Creates a RetryPolicyContext to be used when the using the retry policy to strategy adapter.
     */
    private RetryPolicyContext retryPolicyContext() {
        return RetryPolicyContext.builder()
                                 .request(request)
                                 .originalRequest(context.originalRequest())
                                 .exception(lastException)
                                 .retriesAttempted(retriesAttemptedSoFar())
                                 .executionAttributes(context.executionAttributes())
                                 .httpStatusCode(lastResponse == null ? null : lastResponse.statusCode())
                                 .build();
    }

    private boolean isLongPollingOperation(RequestExecutionContext context) {
        return context.executionAttributes()
                      .getOptionalAttribute(SdkInternalExecutionAttribute.IS_LONG_POLLING)
                      .orElse(false);
    }
}