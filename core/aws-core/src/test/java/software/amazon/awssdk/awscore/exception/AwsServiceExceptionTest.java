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

package software.amazon.awssdk.awscore.exception;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

public class AwsServiceExceptionTest {
    private static final Duration SKEW_ABOVE_THRESHOLD = Duration.ofMinutes(5);

    @ParameterizedTest
    @ValueSource(strings = {
        "InvalidSignatureException",
        "SignatureDoesNotMatch",
        "AuthFailure",
        "RequestTimeTooSkewed",
        "AccessDeniedException"
    })
    void isClockSkewException_whenRecognizedCodeAndSkewExceedsThreshold_returnsTrue(String errorCode) {
        assertThat(exception(SKEW_ABOVE_THRESHOLD, errorCode, 400).isClockSkewException()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(longs = {-5, 5})
    void isClockSkewException_whenPositiveOrNegativeSkewExceedsThreshold_returnsTrue(long skewMinutes) {
        AwsServiceException exception =
            exception(Duration.ofMinutes(skewMinutes), "InvalidSignatureException", 400);

        assertThat(exception.isClockSkewException()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"OtherError", "RequestExpired", "RequestInTheFuture"})
    void isClockSkewException_whenCodeIsNotRecognized_returnsFalse(String errorCode) {
        assertThat(exception(SKEW_ABOVE_THRESHOLD, errorCode, 400).isClockSkewException()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void isClockSkewException_whenOnlyStatusCodeMatchesOldRules_returnsFalse(int statusCode) {
        assertThat(exception(SKEW_ABOVE_THRESHOLD, "OtherError", statusCode).isClockSkewException()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(longs = {-4, 4})
    void isClockSkewException_whenSkewEqualsThreshold_returnsFalse(long skewMinutes) {
        AwsServiceException exception =
            exception(Duration.ofMinutes(skewMinutes), "InvalidSignatureException", 400);

        assertThat(exception.isClockSkewException()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(longs = {-3, 0, 3})
    void isClockSkewException_whenSkewIsBelowThreshold_returnsFalse(long skewMinutes) {
        AwsServiceException exception =
            exception(Duration.ofMinutes(skewMinutes), "InvalidSignatureException", 400);

        assertThat(exception.isClockSkewException()).isFalse();
    }

    @Test
    void isClockSkewException_whenResponseSkewIsMissing_returnsFalse() {
        assertThat(exception(null, "RequestTimeTooSkewed", 400).isClockSkewException()).isFalse();
    }

    @Test
    void toBuilder_preservesClockSkew() {
        AwsServiceException original =
            exception(SKEW_ABOVE_THRESHOLD, "InvalidSignatureException", 400);

        AwsServiceException copy = original.toBuilder().numAttempts(2).build();

        assertThat(copy.toBuilder().clockSkew()).isEqualTo(SKEW_ABOVE_THRESHOLD);
        assertThat(copy.isClockSkewException()).isTrue();
    }

    @Test
    public void exceptionMessage_withExtendedRequestId() {
        AwsServiceException e = AwsServiceException.builder()
                                                   .awsErrorDetails(AwsErrorDetails.builder()
                                                                                   .errorMessage("errorMessage")
                                                                                   .serviceName("serviceName")
                                                                                   .errorCode("errorCode")
                                                                                   .build())
                                                   .statusCode(500)
                                                   .requestId("requestId")
                                                   .extendedRequestId("extendedRequestId")
                                                   .build();
        assertThat(e.getMessage()).isEqualTo("errorMessage (Service: serviceName, Status Code: 500, Request ID: requestId, "
                                             + "Extended Request ID: extendedRequestId)");
    }

    @Test
    public void exceptionMessage_withoutExtendedRequestId() {
        AwsServiceException e = AwsServiceException.builder()
                                                   .awsErrorDetails(AwsErrorDetails.builder()
                                                                                   .errorMessage("errorMessage")
                                                                                   .serviceName("serviceName")
                                                                                   .errorCode("errorCode")
                                                                                   .build())
                                                   .statusCode(500)
                                                   .requestId("requestId")
                                                   .build();
        assertThat(e.getMessage()).isEqualTo("errorMessage (Service: serviceName, Status Code: 500, Request ID: requestId)");
    }

    @ParameterizedTest
    @MethodSource("exceptionMessageTestCases")
    void exceptionMessageTests(Integer numAttempts, String expectedMessage) {
        AwsServiceException e = AwsServiceException.builder()
                                                   .message("errorMessage")
                                                   .numAttempts(numAttempts)
                                                   .awsErrorDetails(AwsErrorDetails.builder()
                                                                                   .errorMessage("errorMessage")
                                                                                   .serviceName("serviceName")
                                                                                   .errorCode("errorCode")
                                                                                   .build())
                                                   .statusCode(500)
                                                   .requestId("requestId")
                                                   .build();

        assertThat(e.getMessage()).isEqualTo(expectedMessage);
        assertThat(e.numAttempts()).isEqualTo(numAttempts);
    }

    private static Stream<Arguments> exceptionMessageTestCases() {
        return Stream.of(
            Arguments.of(
                6,
                "errorMessage (Service: serviceName, Status Code: 500, Request ID: requestId) (SDK Attempt Count: 6)"),
            Arguments.of(
                3,
                "errorMessage (Service: serviceName, Status Code: 500, Request ID: requestId) (SDK Attempt Count: 3)"),
            Arguments.of(
                0,
                "errorMessage (Service: serviceName, Status Code: 500, Request ID: requestId) (SDK Attempt Count: 0)"),
            Arguments.of(
                null,
                "errorMessage (Service: serviceName, Status Code: 500, Request ID: requestId)")
        );
    }

    @ParameterizedTest
    @MethodSource("messageNullabilityTestCases")
    void getMessage_respectsNullBehavior(String testDescription,
                                         AwsServiceException.Builder builder,
                                         String expectedMessage) {
        AwsServiceException e = builder.build();
        assertThat(e.getMessage())
            .as(testDescription)
            .isEqualTo(expectedMessage);
    }

    private static Stream<Arguments> messageNullabilityTestCases() {
        return Stream.of(
            Arguments.of(
                "No message or details set",
                AwsServiceException.builder(),
                null
            ),
            Arguments.of(
                "Explicitly null message without details",
                AwsServiceException.builder().message(null),
                null
            )
        );
    }

    @Test
    public void exceptionMessage_withoutErrorMessage() {
        AwsServiceException e = AwsServiceException.builder()
                                                   .awsErrorDetails(AwsErrorDetails.builder()
                                                                                   .serviceName("serviceName")
                                                                                   .errorCode("errorCode")
                                                                                   .build())
                                                   .statusCode(500)
                                                   .requestId("requestId")
                                                   .build();
        assertThat(e.getMessage()).isEqualTo("(Service: serviceName, Status Code: 500, Request ID: requestId)");
    }

    @ParameterizedTest
    @CsvSource({"ExpiredToken, true",
                "ExpiredTokenException, true",
                "InvalidToken, false",
                "AccessDenied, false",
                "UnrecognizedClientException, false"})
    void isAuthenticationError_whenErrorCode_returnsExpected(String errorCode, boolean expected) {
        AwsServiceException e = AwsServiceException.builder()
                                                   .awsErrorDetails(AwsErrorDetails.builder()
                                                                                   .errorCode(errorCode)
                                                                                   .build())
                                                   .statusCode(400)
                                                   .build();

        assertThat(e.isAuthenticationError()).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ExpiredToken", "ExpiredTokenException"})
    void isAuthenticationError_whenModeledExceptionHasAuthErrorCode_returnsFalse(String errorCode) {
        AwsServiceException e = TestModeledException.builder()
                                                    .awsErrorDetails(AwsErrorDetails.builder().errorCode(errorCode).build())
                                                    .statusCode(400)
                                                    .build();

        assertThat(e.isAuthenticationError()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ExpiredToken", "ExpiredTokenException"})
    void isAuthenticationError_whenServiceBaseExceptionHasAuthErrorCode_returnsTrue(String errorCode) {
        AwsServiceException e = TestServiceException.builder()
                                                    .awsErrorDetails(AwsErrorDetails.builder().errorCode(errorCode).build())
                                                    .statusCode(400)
                                                    .build();

        assertThat(e.isAuthenticationError()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ExpiredToken", "ExpiredTokenException"})
    void isAuthenticationError_whenExceptionImplementsToCopyableBuilderWithoutOverride_returnsTrue(String errorCode) {
        AwsServiceException e = TestCopyableBuilderException.builder()
                                                            .awsErrorDetails(AwsErrorDetails.builder()
                                                                                            .errorCode(errorCode)
                                                                                            .build())
                                                            .statusCode(400)
                                                            .build();

        assertThat(e.isAuthenticationError()).isTrue();
    }

    @Test
    void isAuthenticationError_whenModeledExceptionHasNonAuthErrorCode_returnsFalse() {
        AwsServiceException e = TestModeledException.builder()
                                                    .awsErrorDetails(AwsErrorDetails.builder()
                                                                                    .errorCode("PriorRequestNotComplete")
                                                                                    .build())
                                                    .statusCode(400)
                                                    .build();

        assertThat(e.isAuthenticationError()).isFalse();
    }

    @Test
    void isAuthenticationError_whenNoErrorDetails_returnsFalse() {
        AwsServiceException e = AwsServiceException.builder().statusCode(400).build();

        assertThat(e.isAuthenticationError()).isFalse();
    }

    private AwsServiceException exception(Duration clockSkew, String errorCode, int statusCode) {
        AwsErrorDetails errorDetails =
            AwsErrorDetails.builder()
                           .errorCode(errorCode)
                           .build();

        return AwsServiceException.builder()
                                  .clockSkew(clockSkew)
                                  .awsErrorDetails(errorDetails)
                                  .statusCode(statusCode)
                                  .build();
    }
}
