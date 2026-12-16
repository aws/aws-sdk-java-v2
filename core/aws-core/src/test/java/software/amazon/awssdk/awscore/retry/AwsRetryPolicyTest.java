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
package software.amazon.awssdk.awscore.retry;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static software.amazon.awssdk.awscore.retry.AwsRetryPolicy.defaultRetryCondition;

import java.io.IOException;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.awscore.exception.TestModeledException;
import software.amazon.awssdk.awscore.exception.TestServiceException;
import software.amazon.awssdk.core.exception.NonRetryableException;
import software.amazon.awssdk.core.exception.RetryableException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.retry.RetryPolicyContext;

public class AwsRetryPolicyTest {

    @Test
    public void retriesOnRetryableErrorCodes() {
        assertTrue(shouldRetry(applyErrorCode("PriorRequestNotComplete")));
    }

    @Test
    public void retriesOnAuthenticationErrorCodes() {
        assertTrue(shouldRetry(applyErrorCode("ExpiredToken")));
        assertTrue(shouldRetry(applyErrorCode("ExpiredTokenException")));
    }

    @Test
    public void doesNotRetryOnModeledExceptionWithAuthenticationErrorCode() {
        assertFalse(shouldRetry(applyException(TestModeledException.builder(), "ExpiredToken")));
        assertFalse(shouldRetry(applyException(TestModeledException.builder(), "ExpiredTokenException")));
    }

    @Test
    public void retriesOnServiceBaseExceptionWithAuthenticationErrorCode() {
        assertTrue(shouldRetry(applyException(TestServiceException.builder(), "ExpiredToken")));
        assertTrue(shouldRetry(applyException(TestServiceException.builder(), "ExpiredTokenException")));
    }

    @Test
    public void retriesOnModeledExceptionWithRetryableErrorCode() {
        assertTrue(shouldRetry(applyException(TestModeledException.builder(), "PriorRequestNotComplete")));
    }

    @Test
    public void doesNotRetryOnInvalidToken() {
        assertFalse(shouldRetry(applyErrorCode("InvalidToken")));
    }

    @Test
    public void doesNotRetryOnAuthorizationErrorCodes() {
        assertFalse(shouldRetry(applyErrorCode("AccessDenied")));
        assertFalse(shouldRetry(applyErrorCode("AccessDeniedException")));
    }

    @Test
    public void retriesOnThrottlingExceptions() {
        assertTrue(shouldRetry(applyErrorCode("ThrottlingException")));
        assertTrue(shouldRetry(applyErrorCode("ThrottledException")));
        assertTrue(shouldRetry(applyStatusCode(429)));
    }

    @ParameterizedTest
    @MethodSource("clockSkewErrorCodes")
    void retriesOnClockSkewErrors(String errorCode) {
        assertTrue(shouldRetry(applyErrorCode(errorCode, Duration.ofMinutes(5))));
    }

    @ParameterizedTest
    @MethodSource("clockSkewsAtOrBelowThreshold")
    void doesNotRetryClockSkewAtOrBelowThreshold(Duration clockSkew) {
        assertFalse(shouldRetry(applyErrorCode("InvalidSignatureException", clockSkew)));
    }

    @ParameterizedTest
    @MethodSource("clockSkewsAboveThreshold")
    void retriesClockSkewAboveThreshold(Duration clockSkew) {
        assertTrue(shouldRetry(applyErrorCode("InvalidSignatureException", clockSkew)));
    }

    @Test
    void doesNotRetryClockSkewErrorWithoutResponseSkew() {
        assertFalse(shouldRetry(applyErrorCode("RequestTimeTooSkewed", null)));
    }

    @Test
    public void retriesOnInternalError() {
        assertTrue(shouldRetry(applyStatusCode(500)));
    }

    @Test
    public void retriesOnBadGateway() {
        assertTrue(shouldRetry(applyStatusCode(502)));
    }

    @Test
    public void retriesOnServiceUnavailable() {
        assertTrue(shouldRetry(applyStatusCode(503)));
    }

    @Test
    public void retriesOnGatewayTimeout() {
        assertTrue(shouldRetry(applyStatusCode(504)));
    }

    @Test
    public void retriesOnIOException() {
        assertTrue(shouldRetry(b -> b.exception(SdkClientException.builder()
                                                                  .message("IO")
                                                                  .cause(new IOException())
                                                                  .build())));
    }

    @Test
    public void retriesOnRetryableException() {
        assertTrue(shouldRetry(b -> b.exception(RetryableException.builder().build())));
    }

    @Test
    public void doesNotRetryOnNonRetryableException() {
        assertFalse(shouldRetry(b -> b.exception(NonRetryableException.builder().build())));
    }

    @Test
    public void doesNotRetryOnNonRetryableStatusCode() {
        assertFalse(shouldRetry(applyStatusCode(404)));
    }

    @Test
    public void doesNotRetryOnNonRetryableErrorCode() {
        assertFalse(shouldRetry(applyErrorCode("ValidationError")));
    }

    @Test
    public void retriesOnEC2ThrottledException() {
        AwsServiceException ex = AwsServiceException.builder()
                                                    .awsErrorDetails(AwsErrorDetails.builder()
                                                                                    .errorCode("EC2ThrottledException")
                                                                                    .build())
                                                    .build();

        assertTrue(shouldRetry(b -> b.exception(ex)));
    }

    private boolean shouldRetry(Consumer<RetryPolicyContext.Builder> builder) {
        return defaultRetryCondition().shouldRetry(RetryPolicyContext.builder().applyMutation(builder).build());
    }

    private Consumer<RetryPolicyContext.Builder> applyErrorCode(String errorCode) {
        AwsServiceException.Builder exception = AwsServiceException.builder().statusCode(404);
        exception.awsErrorDetails(AwsErrorDetails.builder().errorCode(errorCode).build());
        return b -> b.exception(exception.build());
    }


    private Consumer<RetryPolicyContext.Builder> applyException(AwsServiceException.Builder exception, String errorCode) {
        exception.statusCode(400);
        exception.awsErrorDetails(AwsErrorDetails.builder().errorCode(errorCode).build());
        return b -> b.exception(exception.build());
    }

    private Consumer<RetryPolicyContext.Builder> applyErrorCode(String errorCode, Duration clockSkew) {
        AwsErrorDetails errorDetails = AwsErrorDetails.builder()
                                                      .errorCode(errorCode)
                                                      .build();

        AwsServiceException.Builder exception = AwsServiceException.builder()
                                                                   .statusCode(404)
                                                                   .awsErrorDetails(errorDetails)
                                                                   .clockSkew(clockSkew);
        return b -> b.exception(exception.build());
    }

    private static Stream<String> clockSkewErrorCodes() {
        return Stream.of("InvalidSignatureException",
                         "SignatureDoesNotMatch",
                         "AuthFailure",
                         "RequestTimeTooSkewed",
                         "AccessDeniedException");
    }

    private static Stream<Duration> clockSkewsAtOrBelowThreshold() {
        Duration threshold = Duration.ofMinutes(4);
        return Stream.of(threshold.negated(), Duration.ofMinutes(-3), Duration.ZERO,
                         Duration.ofMinutes(3), threshold);
    }

    private static Stream<Duration> clockSkewsAboveThreshold() {
        Duration aboveThreshold = Duration.ofMinutes(4).plusNanos(1);
        return Stream.of(aboveThreshold.negated(), aboveThreshold);
    }

    private Consumer<RetryPolicyContext.Builder> applyStatusCode(Integer statusCode) {
        AwsServiceException.Builder exception = AwsServiceException.builder().statusCode(statusCode);
        exception.awsErrorDetails(AwsErrorDetails.builder().errorCode("Foo").build());
        return b -> b.exception(exception.build())
                     .httpStatusCode(statusCode);
    }
}
