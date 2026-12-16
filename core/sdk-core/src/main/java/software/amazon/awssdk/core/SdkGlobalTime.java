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

package software.amazon.awssdk.core;

import software.amazon.awssdk.annotations.SdkProtectedApi;

/**
 * Configures the initial process-wide clock offset for SDK clients created afterward. Clock-skew corrections learned from
 * responses are kept on the client and are not written back to this value.
 *
 * @deprecated There is no direct replacement. The SDK manages clock-skew corrections separately for each client.
 */
@SdkProtectedApi
@Deprecated
public final class SdkGlobalTime {

    /**
     * The time difference in seconds between the running JVM and AWS.
     */
    private static volatile int globalTimeOffset;

    private SdkGlobalTime() {
    }

    /**
     * Returns the initial clock offset used by SDK clients created afterward.
     *
     * @return The initial clock offset, in seconds.
     */
    public static int getGlobalTimeOffset() {
        return globalTimeOffset;
    }

    /**
     * Sets the initial clock offset used by SDK clients created afterward. Existing clients are unaffected, and corrections
     * learned from responses are not written back to this value.
     *
     * @param timeOffset The time difference in seconds between the running JVM and AWS.
     */
    public static void setGlobalTimeOffset(int timeOffset) {
        globalTimeOffset = timeOffset;
    }
}
