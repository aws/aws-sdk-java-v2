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

package software.amazon.awssdk.s3.mockserver.client;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.s3.mockserver.server.S3Server;

public interface MockTransport {

    S3Server newServer();

    SdkAsyncHttpClient.Builder<?> asyncHttpClient(S3Server server);

    default List<String> clientThreadPrefixes() {
        return Collections.emptyList();
    }

    static void install(MockTransport transport) {
        Installed.TRANSPORT.set(transport);
    }

    static void uninstall() {
        Installed.TRANSPORT.set(null);
    }

    static Optional<MockTransport> installed() {
        return Optional.ofNullable(Installed.TRANSPORT.get());
    }

    final class Installed {

        private static final AtomicReference<MockTransport> TRANSPORT = new AtomicReference<>();

        private Installed() {
        }
    }
}
