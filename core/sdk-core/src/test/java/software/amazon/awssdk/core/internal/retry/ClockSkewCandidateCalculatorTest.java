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

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.testutils.LogCaptor;
import software.amazon.awssdk.utils.DateUtils;

class ClockSkewCandidateCalculatorTest {
    private static final Instant REQUEST_SENT_TIME = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant RESPONSE_RECEIVED_TIME = REQUEST_SENT_TIME.plusSeconds(10);

    private final ClockSkewCandidateCalculator calculator = new ClockSkewCandidateCalculator();

    @Test
    void calculate_whenResponseIsUsable_usesResponseReceivedTime() {
        SdkHttpFullResponse response = responseWithDate(RESPONSE_RECEIVED_TIME.minus(Duration.ofMinutes(5)));

        assertThat(calculator.calculate(response, REQUEST_SENT_TIME, RESPONSE_RECEIVED_TIME))
            .hasValue(Duration.ofMinutes(5));
    }

    @Test
    void calculate_whenServiceClockIsAhead_returnsNegativeSkew() {
        SdkHttpFullResponse response = responseWithDate(RESPONSE_RECEIVED_TIME.plus(Duration.ofMinutes(5)));

        assertThat(calculator.calculate(response, REQUEST_SENT_TIME, RESPONSE_RECEIVED_TIME))
            .hasValue(Duration.ofMinutes(-5));
    }

    @Test
    void calculate_whenRequestHasLongServerProcessing_returnsZero() {
        Instant responseReceivedTime = REQUEST_SENT_TIME.plusSeconds(620);
        SdkHttpFullResponse response = responseWithDate(responseReceivedTime);

        assertThat(calculator.calculate(response, REQUEST_SENT_TIME, responseReceivedTime))
            .hasValue(Duration.ZERO);
    }

    @Test
    void calculate_whenResponseHasLatency_includesResponseLatency() {
        Instant responseReceivedTime = REQUEST_SENT_TIME.plusSeconds(2);
        SdkHttpFullResponse response = responseWithDate(REQUEST_SENT_TIME.plusSeconds(1));

        assertThat(calculator.calculate(response, REQUEST_SENT_TIME, responseReceivedTime))
            .hasValue(Duration.ofSeconds(1));
    }

    @Test
    void calculate_whenResponseIsNull_returnsEmpty() {
        assertThat(calculator.calculate(null, REQUEST_SENT_TIME, RESPONSE_RECEIVED_TIME)).isEmpty();
    }

    @Test
    void calculate_whenRequestSentTimeIsNull_returnsEmpty() {
        assertThat(calculator.calculate(responseWithDate(RESPONSE_RECEIVED_TIME), null, RESPONSE_RECEIVED_TIME)).isEmpty();
    }

    @Test
    void calculate_whenResponseReceivedTimeIsNull_returnsEmpty() {
        assertThat(calculator.calculate(responseWithDate(RESPONSE_RECEIVED_TIME), REQUEST_SENT_TIME, null)).isEmpty();
    }

    @Test
    void calculate_whenDateIsMissing_returnsEmpty() {
        SdkHttpFullResponse response = SdkHttpFullResponse.builder().build();

        assertThat(calculator.calculate(response, REQUEST_SENT_TIME, RESPONSE_RECEIVED_TIME)).isEmpty();
    }

    @Test
    void calculate_whenDateIsInvalid_returnsEmpty() {
        SdkHttpFullResponse response = responseWithDate("invalid");

        assertThat(calculator.calculate(response, REQUEST_SENT_TIME, RESPONSE_RECEIVED_TIME)).isEmpty();
    }

    @Test
    void calculate_whenDateIsInvalid_doesNotLogDateValue() {
        String dateValue = "private-date-value";
        SdkHttpFullResponse response = responseWithDate(dateValue);

        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            calculator.calculate(response, REQUEST_SENT_TIME, RESPONSE_RECEIVED_TIME);

            assertThat(logCaptor.loggedEvents())
                .noneMatch(event -> event.getMessage().getFormattedMessage().contains(dateValue) ||
                                    String.valueOf(event.getThrown()).contains(dateValue));
        }
    }

    @Test
    void calculate_whenAgeHeaderIsPresent_returnsEmpty() {
        SdkHttpFullResponse response = responseWithDate(REQUEST_SENT_TIME)
            .toBuilder()
            .putHeader("Age", "0")
            .build();

        assertThat(calculator.calculate(response, REQUEST_SENT_TIME, RESPONSE_RECEIVED_TIME)).isEmpty();
    }

    @Test
    void calculate_whenRequestExceedsMaximumTrustedDuration_returnsEmpty() {
        Instant responseReceivedTime = REQUEST_SENT_TIME.plus(Duration.ofMinutes(15)).plusNanos(1);
        SdkHttpFullResponse response = responseWithDate(REQUEST_SENT_TIME);

        assertThat(calculator.calculate(response, REQUEST_SENT_TIME, responseReceivedTime)).isEmpty();
    }

    @Test
    void calculate_whenResponseTimePrecedesRequestTime_returnsCandidate() {
        Instant responseReceivedTime = REQUEST_SENT_TIME.minusNanos(1);
        SdkHttpFullResponse response = responseWithDate(REQUEST_SENT_TIME);

        assertThat(calculator.calculate(response, REQUEST_SENT_TIME, responseReceivedTime))
            .hasValue(Duration.ofNanos(-1));
    }

    @Test
    void calculate_whenRequestTakesMaximumTrustedDuration_returnsValue() {
        Instant responseReceivedTime = REQUEST_SENT_TIME.plus(Duration.ofMinutes(15));
        SdkHttpFullResponse response = responseWithDate(REQUEST_SENT_TIME);

        assertThat(calculator.calculate(response, REQUEST_SENT_TIME, responseReceivedTime))
            .hasValue(Duration.ofMinutes(15));
    }

    private SdkHttpFullResponse responseWithDate(Instant date) {
        return responseWithDate(DateUtils.formatRfc822Date(date));
    }

    private SdkHttpFullResponse responseWithDate(String date) {
        return SdkHttpFullResponse.builder()
                                  .putHeader("Date", date)
                                  .build();
    }
}
