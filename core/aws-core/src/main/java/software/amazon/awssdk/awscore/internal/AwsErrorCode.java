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

package software.amazon.awssdk.awscore.internal;

import static java.util.Collections.unmodifiableSet;

import java.util.HashSet;
import java.util.Set;
import software.amazon.awssdk.annotations.SdkInternalApi;

/**
 * Contains AWS error codes.
 */
@SdkInternalApi
public final class AwsErrorCode {

    public static final Set<String> RETRYABLE_ERROR_CODES;
    public static final Set<String> THROTTLING_ERROR_CODES;
    public static final Set<String> CLOCK_SKEW_ERROR_CODES;
    public static final Set<String> AUTH_ERROR_CODES;

    static {
        Set<String> throttlingErrorCodes = new HashSet<>(9);
        throttlingErrorCodes.add("Throttling");
        throttlingErrorCodes.add("ThrottlingException");
        throttlingErrorCodes.add("ThrottledException");
        throttlingErrorCodes.add("ProvisionedThroughputExceededException");
        throttlingErrorCodes.add("SlowDown");
        throttlingErrorCodes.add("TooManyRequestsException");
        throttlingErrorCodes.add("RequestLimitExceeded");
        throttlingErrorCodes.add("BandwidthLimitExceeded");
        throttlingErrorCodes.add("RequestThrottled");
        throttlingErrorCodes.add("RequestThrottledException");
        throttlingErrorCodes.add("EC2ThrottledException");
        throttlingErrorCodes.add("TransactionInProgressException");
        THROTTLING_ERROR_CODES = unmodifiableSet(throttlingErrorCodes);

        Set<String> clockSkewErrorCodes = new HashSet<>(5);
        clockSkewErrorCodes.add("InvalidSignatureException");
        clockSkewErrorCodes.add("SignatureDoesNotMatch");
        clockSkewErrorCodes.add("AuthFailure");
        clockSkewErrorCodes.add("RequestTimeTooSkewed");
        clockSkewErrorCodes.add("AccessDeniedException");
        CLOCK_SKEW_ERROR_CODES = unmodifiableSet(clockSkewErrorCodes);

        Set<String> retryableErrorCodes = new HashSet<>(6);
        retryableErrorCodes.add("PriorRequestNotComplete");
        retryableErrorCodes.add("RequestTimeout");
        retryableErrorCodes.add("RequestTimeoutException");
        retryableErrorCodes.add("InternalError");
        retryableErrorCodes.add("ExpiredToken");
        retryableErrorCodes.add("ExpiredTokenException");
        RETRYABLE_ERROR_CODES = unmodifiableSet(retryableErrorCodes);

        Set<String> authErrorCodes = new HashSet<>(2);
        authErrorCodes.add("ExpiredToken");
        authErrorCodes.add("ExpiredTokenException");
        AUTH_ERROR_CODES = unmodifiableSet(authErrorCodes);
    }

    private AwsErrorCode() {
    }

    public static boolean isThrottlingErrorCode(String errorCode) {
        return THROTTLING_ERROR_CODES.contains(errorCode);
    }

    public static boolean isClockSkewErrorCode(String errorCode) {
        return CLOCK_SKEW_ERROR_CODES.contains(errorCode);
    }

    public static boolean isRetryableErrorCode(String errorCode) {
        return RETRYABLE_ERROR_CODES.contains(errorCode);
    }

    public static boolean isAuthenticationErrorCode(String errorCode) {
        return AUTH_ERROR_CODES.contains(errorCode);
    }
}
