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

package software.amazon.awssdk.http;

import software.amazon.awssdk.annotations.SdkProtectedApi;

/**
 * An executable HTTP request that can notify the SDK when final response headers arrive.
 */
@SdkProtectedApi
public interface ResponseTimingHttpRequest extends ExecutableHttpRequest {

    /**
     * Registers a callback before {@link #call()} that runs when the final response headers arrive.
     * The callback may run on a transport I/O thread and should return promptly.
     *
     * @param callback The non-null callback to invoke.
     */
    void responseHeadersReceivedCallback(Runnable callback);
}
