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

package software.amazon.awssdk.core.internal.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.SdkGlobalTime;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;
import software.amazon.awssdk.core.internal.InternalCoreExecutionAttribute;
import software.amazon.awssdk.http.SdkHttpResponse;

@SuppressWarnings("deprecation")
class HttpClientDependenciesTest {
    private static final Instant REQUEST_SENT_TIME = Instant.parse("2026-01-01T00:05:00Z");
    private static final Instant RESPONSE_RECEIVED_TIME = REQUEST_SENT_TIME.plusSeconds(1);

    private int originalGlobalTimeOffset;

    @BeforeEach
    void setUp() {
        originalGlobalTimeOffset = SdkGlobalTime.getGlobalTimeOffset();
        SdkGlobalTime.setGlobalTimeOffset(0);
    }

    @AfterEach
    void tearDown() {
        SdkGlobalTime.setGlobalTimeOffset(originalGlobalTimeOffset);
    }

    @Test
    void updateClockSkew_whenCandidateIsValid_updatesResponseOperationClientAndLegacyState() {
        HttpClientDependencies dependencies = dependencies();
        ExecutionAttributes attributes = new ExecutionAttributes();

        dependencies.updateClockSkew(responseWithDate("Thu, 01 Jan 2026 00:00:00 GMT"),
                                     REQUEST_SENT_TIME,
                                     RESPONSE_RECEIVED_TIME,
                                     attributes);

        Duration expectedOffset = Duration.ofSeconds(301);
        assertThat(attributes.getAttribute(InternalCoreExecutionAttribute.RESPONSE_CLOCK_SKEW))
            .isEqualTo(expectedOffset);
        assertThat(attributes.getAttribute(InternalCoreExecutionAttribute.ATTEMPT_TIME_OFFSET))
            .isEqualTo(expectedOffset);
        assertThat(attributes.getAttribute(SdkExecutionAttribute.TIME_OFFSET)).isEqualTo(301);
        assertThat(dependencies.timeOffset()).isEqualTo(expectedOffset);
    }

    @Test
    void updateClockSkew_whenCandidateIsInvalid_clearsResponseAndPreservesOperationAndClientState() {
        HttpClientDependencies dependencies = dependencies();
        dependencies.updateTimeOffset(Duration.ofSeconds(60));
        ExecutionAttributes attributes =
            new ExecutionAttributes()
                .putAttribute(SdkExecutionAttribute.TIME_OFFSET, 123)
                .putAttribute(InternalCoreExecutionAttribute.ATTEMPT_TIME_OFFSET, Duration.ofSeconds(123))
                .putAttribute(InternalCoreExecutionAttribute.RESPONSE_CLOCK_SKEW, Duration.ofMinutes(5));

        dependencies.updateClockSkew(SdkHttpResponse.builder().statusCode(200).build(),
                                     REQUEST_SENT_TIME,
                                     RESPONSE_RECEIVED_TIME,
                                     attributes);

        assertThat(attributes.getAttribute(InternalCoreExecutionAttribute.RESPONSE_CLOCK_SKEW)).isNull();
        assertThat(attributes.getAttribute(InternalCoreExecutionAttribute.ATTEMPT_TIME_OFFSET))
            .isEqualTo(Duration.ofSeconds(123));
        assertThat(attributes.getAttribute(SdkExecutionAttribute.TIME_OFFSET)).isEqualTo(123);
        assertThat(dependencies.timeOffset()).isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    void updateClockSkew_whenOperationAlreadyStarted_updatesThatOperation() {
        HttpClientDependencies dependencies = dependencies();
        dependencies.updateTimeOffset(Duration.ofMinutes(2));
        ExecutionAttributes attributes = new ExecutionAttributes();
        assertThat(dependencies.seedAttemptTimeOffset(attributes)).isEqualTo(Duration.ofMinutes(2));

        dependencies.updateClockSkew(responseWithDate("Thu, 01 Jan 2026 00:00:01 GMT"),
                                     REQUEST_SENT_TIME,
                                     RESPONSE_RECEIVED_TIME,
                                     attributes);

        assertThat(dependencies.seedAttemptTimeOffset(attributes)).isEqualTo(Duration.ofMinutes(5));
        assertThat(attributes.getAttribute(SdkExecutionAttribute.TIME_OFFSET)).isEqualTo(300);
    }

    @Test
    void seedAttemptTimeOffset_whenAttemptOffsetExists_preservesAttemptAndLegacyValues() {
        HttpClientDependencies dependencies = dependencies();
        dependencies.updateTimeOffset(Duration.ofMinutes(3));
        ExecutionAttributes attributes =
            new ExecutionAttributes()
                .putAttribute(InternalCoreExecutionAttribute.ATTEMPT_TIME_OFFSET, Duration.ofMinutes(1))
                .putAttribute(SdkExecutionAttribute.TIME_OFFSET, 30);

        Duration result = dependencies.seedAttemptTimeOffset(attributes);

        assertThat(result).isEqualTo(Duration.ofMinutes(1));
        assertThat(attributes.getAttribute(InternalCoreExecutionAttribute.ATTEMPT_TIME_OFFSET))
            .isEqualTo(Duration.ofMinutes(1));
        assertThat(attributes.getAttribute(SdkExecutionAttribute.TIME_OFFSET)).isEqualTo(30);
    }

    @Test
    void seedAttemptTimeOffset_whenOnlyLegacyOffsetExists_usesLegacyOffset() {
        HttpClientDependencies dependencies = dependencies();
        dependencies.updateTimeOffset(Duration.ofMinutes(3));
        ExecutionAttributes attributes =
            new ExecutionAttributes().putAttribute(SdkExecutionAttribute.TIME_OFFSET, 45);

        Duration result = dependencies.seedAttemptTimeOffset(attributes);

        assertThat(result).isEqualTo(Duration.ofSeconds(45));
        assertThat(attributes.getAttribute(InternalCoreExecutionAttribute.ATTEMPT_TIME_OFFSET))
            .isEqualTo(Duration.ofSeconds(45));
        assertThat(attributes.getAttribute(SdkExecutionAttribute.TIME_OFFSET)).isEqualTo(45);
    }

    @Test
    void seedAttemptTimeOffset_whenAnotherOperationUpdatesClient_preservesRunningOperation() throws Exception {
        HttpClientDependencies dependencies = dependencies();
        ExecutionAttributes runningOperation = new ExecutionAttributes();
        CountDownLatch runningOperationSeeded = new CountDownLatch(1);
        CountDownLatch clientOffsetUpdated = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            Future<Duration> runningOperationOffset = executor.submit(() -> {
                assertThat(dependencies.seedAttemptTimeOffset(runningOperation)).isEqualTo(Duration.ZERO);
                runningOperationSeeded.countDown();
                assertThat(clientOffsetUpdated.await(5, TimeUnit.SECONDS)).isTrue();
                return dependencies.seedAttemptTimeOffset(runningOperation);
            });

            Future<?> updatingOperation = executor.submit(() -> {
                assertThat(runningOperationSeeded.await(5, TimeUnit.SECONDS)).isTrue();
                dependencies.updateClockSkew(responseWithDate("Thu, 01 Jan 2026 00:00:01 GMT"),
                                             REQUEST_SENT_TIME,
                                             RESPONSE_RECEIVED_TIME,
                                             new ExecutionAttributes());
                clientOffsetUpdated.countDown();
                return null;
            });

            updatingOperation.get(5, TimeUnit.SECONDS);
            assertThat(runningOperationOffset.get(5, TimeUnit.SECONDS)).isEqualTo(Duration.ZERO);
            assertThat(dependencies.seedAttemptTimeOffset(new ExecutionAttributes())).isEqualTo(Duration.ofMinutes(5));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void updateClockSkew_whenCandidateExceedsLegacyRange_retainsDurationAndClampsLegacyProjection() {
        HttpClientDependencies dependencies = dependencies();
        ExecutionAttributes attributes = new ExecutionAttributes();
        Instant serverTime = Instant.parse("2099-01-01T00:00:00Z");
        Duration expectedOffset = Duration.between(serverTime, RESPONSE_RECEIVED_TIME);

        dependencies.updateClockSkew(responseWithDate("Thu, 01 Jan 2099 00:00:00 GMT"),
                                     REQUEST_SENT_TIME,
                                     RESPONSE_RECEIVED_TIME,
                                     attributes);

        assertThat(attributes.getAttribute(InternalCoreExecutionAttribute.RESPONSE_CLOCK_SKEW))
            .isEqualTo(expectedOffset);
        assertThat(attributes.getAttribute(InternalCoreExecutionAttribute.ATTEMPT_TIME_OFFSET))
            .isEqualTo(expectedOffset);
        assertThat(attributes.getAttribute(SdkExecutionAttribute.TIME_OFFSET)).isEqualTo(Integer.MIN_VALUE);
        assertThat(dependencies.timeOffset()).isEqualTo(expectedOffset);
    }

    @Test
    void legacyTimeOffset_whenDurationExceedsIntegerRange_clampsProjection() {
        assertThat(HttpClientDependencies.legacyTimeOffset(Duration.ofSeconds((long) Integer.MAX_VALUE + 1)))
            .isEqualTo(Integer.MAX_VALUE);
        assertThat(HttpClientDependencies.legacyTimeOffset(Duration.ofSeconds((long) Integer.MIN_VALUE - 1)))
            .isEqualTo(Integer.MIN_VALUE);
    }

    @Test
    void clientTime_whenGlobalOffsetChanges_affectsOnlyClientsCreatedLater() {
        SdkGlobalTime.setGlobalTimeOffset(60);
        HttpClientDependencies firstClient = dependencies();

        SdkGlobalTime.setGlobalTimeOffset(120);
        HttpClientDependencies secondClient = dependencies();

        assertThat(firstClient.timeOffset()).isEqualTo(Duration.ofSeconds(60));
        assertThat(secondClient.timeOffset()).isEqualTo(Duration.ofSeconds(120));

        firstClient.updateClockSkew(responseWithDate("Thu, 01 Jan 2026 00:00:00 GMT"),
                                    REQUEST_SENT_TIME,
                                    RESPONSE_RECEIVED_TIME,
                                    new ExecutionAttributes());
        HttpClientDependencies thirdClient = dependencies();

        assertThat(firstClient.timeOffset()).isEqualTo(Duration.ofSeconds(301));
        assertThat(thirdClient.timeOffset()).isEqualTo(Duration.ofSeconds(120));
        assertThat(SdkGlobalTime.getGlobalTimeOffset()).isEqualTo(120);
    }

    @Test
    void correctionDisabled_ignoresGlobalOperationAndResponseOffsets() {
        SdkGlobalTime.setGlobalTimeOffset(120);
        HttpClientDependencies dependencies = dependencies(false);
        ExecutionAttributes attributes =
            new ExecutionAttributes()
                .putAttribute(SdkExecutionAttribute.TIME_OFFSET, 60)
                .putAttribute(InternalCoreExecutionAttribute.ATTEMPT_TIME_OFFSET, Duration.ofSeconds(60))
                .putAttribute(InternalCoreExecutionAttribute.RESPONSE_CLOCK_SKEW, Duration.ofSeconds(60));

        assertThat(dependencies.clockSkewCorrectionEnabled()).isFalse();
        assertThat(dependencies.timeOffset()).isZero();
        assertThat(dependencies.seedAttemptTimeOffset(attributes)).isZero();

        dependencies.updateTimeOffset(Duration.ofMinutes(3));
        dependencies.updateClockSkew(responseWithDate("Thu, 01 Jan 2026 00:00:00 GMT"),
                                     REQUEST_SENT_TIME,
                                     RESPONSE_RECEIVED_TIME,
                                     attributes);

        assertThat(dependencies.timeOffset()).isZero();
        assertThat(attributes.getAttribute(InternalCoreExecutionAttribute.RESPONSE_CLOCK_SKEW)).isNull();
        assertThat(attributes.getAttribute(InternalCoreExecutionAttribute.ATTEMPT_TIME_OFFSET))
            .isEqualTo(Duration.ofSeconds(60));
        assertThat(attributes.getAttribute(SdkExecutionAttribute.TIME_OFFSET)).isEqualTo(60);
    }

    private HttpClientDependencies dependencies() {
        return dependencies(null);
    }

    private HttpClientDependencies dependencies(Boolean clockSkewCorrectionEnabled) {
        return HttpClientDependencies.builder()
                                     .clientConfiguration(
                                         SdkClientConfiguration.builder()
                                                               .option(SdkClientOption.CLOCK_SKEW_CORRECTION_ENABLED,
                                                                       clockSkewCorrectionEnabled)
                                                               .build())
                                     .build();
    }

    private SdkHttpResponse responseWithDate(String date) {
        return SdkHttpResponse.builder()
                              .statusCode(200)
                              .putHeader("Date", date)
                              .build();
    }
}
