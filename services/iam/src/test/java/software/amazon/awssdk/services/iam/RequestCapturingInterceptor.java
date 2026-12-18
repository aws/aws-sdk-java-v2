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

package software.amazon.awssdk.services.iam;

import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.http.SdkHttpRequest;

/**
 * Registered as a global interceptor for this module's tests, because a client built by {@code create()} accepts no
 * interceptors. While enabled, it records the signed request and stops it before it is sent.
 */
public final class RequestCapturingInterceptor implements ExecutionInterceptor {
    private static volatile boolean enabled;
    private static volatile SdkHttpRequest capturedRequest;

    static void enable() {
        capturedRequest = null;
        enabled = true;
    }

    static void disable() {
        enabled = false;
        capturedRequest = null;
    }

    static SdkHttpRequest capturedRequest() {
        return capturedRequest;
    }

    @Override
    public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes executionAttributes) {
        if (enabled) {
            capturedRequest = context.httpRequest();
            throw new RequestCapturedException();
        }
    }

    static final class RequestCapturedException extends RuntimeException {
        RequestCapturedException() {
            super("Request captured before transmission");
        }
    }
}
