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

import static software.amazon.awssdk.utils.Validate.paramNotNull;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;
import software.amazon.awssdk.core.internal.InternalCoreExecutionAttribute;
import software.amazon.awssdk.core.internal.SdkInternalTestAdvancedClientOption;
import software.amazon.awssdk.core.internal.http.pipeline.RequestPipeline;
import software.amazon.awssdk.core.internal.http.pipeline.RequestPipelineBuilder;
import software.amazon.awssdk.core.internal.retry.ClockSkewCandidateCalculator;
import software.amazon.awssdk.core.internal.useragent.UserAgentHeaderCache;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.utils.SdkAutoCloseable;

/**
 * Client scoped dependencies of {@link AmazonSyncHttpClient} and {@link AmazonAsyncHttpClient}.
 * May be injected into constructors of {@link RequestPipeline} implementations by {@link RequestPipelineBuilder}.
 */
@SdkInternalApi
public final class HttpClientDependencies implements SdkAutoCloseable {
    /**
     * Time offset may be mutated by {@link RequestPipeline} implementations if a clock skew is detected.
     */
    private final SdkClientTime sdkClientTime;
    private final ClockSkewCandidateCalculator clockSkewCandidateCalculator;
    private final SdkClientConfiguration clientConfiguration;
    private final boolean clockSkewCorrectionEnabled;
    private final Clock clock;

    /**
     * Shared by every copy made through {@link #toBuilder()}, so the copies the client handlers make for each call use
     * one cache per client.
     */
    private final UserAgentHeaderCache userAgentHeaderCache;

    private HttpClientDependencies(Builder builder) {
        this.clientConfiguration = paramNotNull(builder.clientConfiguration, "ClientConfiguration");
        this.clockSkewCorrectionEnabled =
            !Boolean.FALSE.equals(clientConfiguration.option(SdkClientOption.CLOCK_SKEW_CORRECTION_ENABLED));
        Clock configuredClock = clientConfiguration.option(SdkInternalTestAdvancedClientOption.CLIENT_CLOCK);
        this.clock = configuredClock == null ? Clock.systemUTC() : configuredClock;
        this.sdkClientTime = clockSkewCorrectionEnabled
                             ? builder.sdkClientTime != null ? builder.sdkClientTime : new SdkClientTime()
                             : null;
        this.clockSkewCandidateCalculator =
            builder.clockSkewCandidateCalculator != null
            ? builder.clockSkewCandidateCalculator
            : new ClockSkewCandidateCalculator();
        this.userAgentHeaderCache = builder.userAgentHeaderCache != null
                                    ? builder.userAgentHeaderCache
                                    : new UserAgentHeaderCache();
    }

    public static Builder builder() {
        return new Builder();
    }

    public SdkClientConfiguration clientConfiguration() {
        return clientConfiguration;
    }

    public UserAgentHeaderCache userAgentHeaderCache() {
        return userAgentHeaderCache;
    }

    /**
     * @return The calculator used to calculate clock-offset candidates.
     */
    public ClockSkewCandidateCalculator clockSkewCandidateCalculator() {
        return clockSkewCandidateCalculator;
    }

    /**
     * @return Current time offset. This is mutable and should not be cached.
     */
    public Duration timeOffset() {
        return clockSkewCorrectionEnabled ? sdkClientTime.getTimeOffset() : Duration.ZERO;
    }

    /**
     * Returns the offset that should initialize a new operation.
     */
    public Duration initialTimeOffset() {
        return timeOffset();
    }

    /**
     * Returns whether clock-skew correction is enabled for this client.
     */
    public boolean clockSkewCorrectionEnabled() {
        return clockSkewCorrectionEnabled;
    }

    /**
     * Returns the unadjusted clock used by request signing and response timing.
     */
    public Clock clock() {
        return clock;
    }

    /**
     * Returns the operation offset, initializing it from existing operation or client state when necessary.
     */
    public Duration seedAttemptTimeOffset(ExecutionAttributes executionAttributes) {
        if (!clockSkewCorrectionEnabled) {
            return Duration.ZERO;
        }

        Duration attemptTimeOffset =
            executionAttributes.getAttribute(InternalCoreExecutionAttribute.ATTEMPT_TIME_OFFSET);
        if (attemptTimeOffset == null) {
            Integer legacyTimeOffset = executionAttributes.getAttribute(SdkExecutionAttribute.TIME_OFFSET);
            attemptTimeOffset = legacyTimeOffset == null ? initialTimeOffset() : Duration.ofSeconds(legacyTimeOffset);
            executionAttributes.putAttribute(InternalCoreExecutionAttribute.ATTEMPT_TIME_OFFSET, attemptTimeOffset);
        }
        executionAttributes.putAttributeIfAbsent(SdkExecutionAttribute.TIME_OFFSET, legacyTimeOffset(attemptTimeOffset));
        return attemptTimeOffset;
    }

    /**
     * Updates the client offset.
     */
    public void updateTimeOffset(Duration timeOffset) {
        if (clockSkewCorrectionEnabled) {
            sdkClientTime.setTimeOffset(timeOffset);
        }
    }

    /**
     * Calculates and records the clock offset from an HTTP response.
     */
    public void updateClockSkew(SdkHttpResponse response,
                                Instant requestSentTime,
                                Instant responseReceivedTime,
                                ExecutionAttributes executionAttributes) {
        executionAttributes.putAttribute(InternalCoreExecutionAttribute.RESPONSE_CLOCK_SKEW, null);
        if (!clockSkewCorrectionEnabled) {
            return;
        }

        Optional<Duration> clockSkewCandidate =
            clockSkewCandidateCalculator.calculate(response, requestSentTime, responseReceivedTime);
        if (!clockSkewCandidate.isPresent()) {
            return;
        }

        Duration timeOffset = clockSkewCandidate.get();
        executionAttributes.putAttribute(InternalCoreExecutionAttribute.RESPONSE_CLOCK_SKEW, timeOffset);
        executionAttributes.putAttribute(InternalCoreExecutionAttribute.ATTEMPT_TIME_OFFSET, timeOffset);
        executionAttributes.putAttribute(SdkExecutionAttribute.TIME_OFFSET, legacyTimeOffset(timeOffset));
        updateTimeOffset(timeOffset);
    }

    /**
     * Converts a duration to the whole-second representation used by legacy signers.
     */
    public static int legacyTimeOffset(Duration timeOffset) {
        long seconds = timeOffset.getSeconds();
        if (seconds > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        if (seconds < Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        return (int) seconds;
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    @Override
    public void close() {
        this.clientConfiguration.close();
    }

    /**
     * Builder for {@link HttpClientDependencies}.
     */
    public static class Builder {
        private SdkClientTime sdkClientTime;
        private ClockSkewCandidateCalculator clockSkewCandidateCalculator;
        private SdkClientConfiguration clientConfiguration;
        private UserAgentHeaderCache userAgentHeaderCache;

        private Builder() {
        }

        private Builder(HttpClientDependencies from) {
            this.sdkClientTime = from.sdkClientTime;
            this.clientConfiguration = from.clientConfiguration;
            this.clockSkewCandidateCalculator = from.clockSkewCandidateCalculator;
            this.userAgentHeaderCache = from.userAgentHeaderCache;
        }

        public Builder clockSkewCandidateCalculator(ClockSkewCandidateCalculator clockSkewCandidateCalculator) {
            this.clockSkewCandidateCalculator = clockSkewCandidateCalculator;
            return this;
        }

        public Builder clientConfiguration(SdkClientConfiguration clientConfiguration) {
            this.clientConfiguration = clientConfiguration;
            return this;
        }

        public Builder clientConfiguration(Consumer<SdkClientConfiguration.Builder> clientConfiguration) {
            SdkClientConfiguration.Builder c = SdkClientConfiguration.builder();
            clientConfiguration.accept(c);
            clientConfiguration(c.build());
            return this;
        }

        public HttpClientDependencies build() {
            return new HttpClientDependencies(this);
        }
    }
}
