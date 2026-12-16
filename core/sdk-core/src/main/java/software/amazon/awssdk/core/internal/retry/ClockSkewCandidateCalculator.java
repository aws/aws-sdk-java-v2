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

package software.amazon.awssdk.core.internal.retry;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.core.retry.ClockSkew;
import software.amazon.awssdk.http.SdkHttpResponse;

/**
 * Calculates clock-skew candidates from HTTP response timing information.
 */
@ThreadSafe
@SdkInternalApi
public final class ClockSkewCandidateCalculator {
    private static final Duration MAX_TRUSTED_REQUEST_DURATION = Duration.ofMinutes(15);

    public Optional<Duration> calculate(SdkHttpResponse response,
                                        Instant requestSentTime,
                                        Instant responseReceivedTime) {
        if (response == null || requestSentTime == null || responseReceivedTime == null) {
            return Optional.empty();
        }

        if (response.firstMatchingHeader("Age").isPresent()) {
            return Optional.empty();
        }

        Duration requestDuration = Duration.between(requestSentTime, responseReceivedTime);
        if (requestDuration.compareTo(MAX_TRUSTED_REQUEST_DURATION) > 0) {
            return Optional.empty();
        }

        Optional<Instant> serverTime = ClockSkew.getServerTime(response);
        if (!serverTime.isPresent()) {
            return Optional.empty();
        }

        return Optional.of(ClockSkew.getClockSkew(responseReceivedTime, serverTime.get()));
    }
}
