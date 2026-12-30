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

package software.amazon.awssdk.core.internal;

import java.time.Duration;
import java.time.Instant;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.core.interceptor.ExecutionAttribute;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;
import software.amazon.awssdk.core.internal.metrics.RequestBodyMetrics;
import software.amazon.awssdk.retries.api.RetryToken;

/**
 * Attributes that can be applied to all sdk requests. These attributes are only used internally by the core to
 * handle executions through the pipeline.
 */
@SdkInternalApi
public final class InternalCoreExecutionAttribute extends SdkExecutionAttribute {
    /**
     * The key to store the execution attempt number that is used by handlers in the async request pipeline to help
     * regulate their behavior.
     */
    public static final ExecutionAttribute<Integer> EXECUTION_ATTEMPT =
        new ExecutionAttribute<>("SdkInternalExecutionAttempt");

    public static final ExecutionAttribute<RetryToken> RETRY_TOKEN =
        new ExecutionAttribute<>("SdkInternalRetryToken");

    /**
     * Metrics for tracking request body bytes written and timing for WRITE_THROUGHPUT calculation.
     */
    public static final ExecutionAttribute<RequestBodyMetrics> REQUEST_BODY_METRICS =
        new ExecutionAttribute<>("RequestBodyMetrics");

    public static final ExecutionAttribute<Instant> RESPONSE_RECEIVED_TIME =
        new ExecutionAttribute<>("SdkInternalResponseReceivedTime");

    /**
     * The clock offset calculated from the current response.
     */
    public static final ExecutionAttribute<Duration> RESPONSE_CLOCK_SKEW =
        new ExecutionAttribute<>("ResponseClockSkew");

    /**
     * The clock offset used to sign the current operation.
     */
    public static final ExecutionAttribute<Duration> ATTEMPT_TIME_OFFSET =
        new ExecutionAttribute<>("AttemptTimeOffset");

    private InternalCoreExecutionAttribute() {
    }
}
