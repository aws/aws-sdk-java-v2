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

package software.amazon.awssdk.s3.mockserver.testarchive;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Objects;
import java.util.Optional;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import software.amazon.awssdk.s3.mockserver.client.MockTransport;
import software.amazon.awssdk.s3.mockserver.invariants.ObservationSink;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.server.wiremock.MockS3;

public class MockServerLifecycle implements BeforeEachCallback {

    private static final ExtensionContext.Namespace NAMESPACE =
            ExtensionContext.Namespace.create(MockServerLifecycle.class);

    @Override
    public void beforeEach(ExtensionContext context) {
        S3TestBase test = (S3TestBase) context.getRequiredTestInstance();
        S3Server server = containerOf(context)
                .getStore(NAMESPACE)
                .getOrComputeIfAbsent(Thread.currentThread().getName(),
                        key -> new Holder(open()), Holder.class)
                .server();
        test.attachMockServer(server);
        test.attachSink(ObservationSink.open(context.getRequiredTestClass().getSimpleName() + "#"
                + context.getRequiredTestMethod().getName() + " " + context.getDisplayName()));
    }

    private static ExtensionContext containerOf(ExtensionContext context) {
        ExtensionContext current = context;
        while (current.getTestMethod().isPresent() && current.getParent().isPresent()) {
            current = current.getParent().get();
        }
        return current;
    }

    static S3Server open() {
        Optional<MockTransport> transport = MockTransport.installed();
        if (transport.isPresent()) {
            return transport.get().newServer();
        }
        try {
            return new MockS3();
        } catch (IOException e) {
            throw new UncheckedIOException("could not start a MockS3", e);
        }
    }

    private static final class Holder implements ExtensionContext.Store.CloseableResource {
        private final S3Server server;

        private Holder(S3Server server) {
            this.server = server;
        }

        public S3Server server() {
            return server;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            Holder that = (Holder) o;
            return Objects.equals(server, that.server);
        }

        @Override
        public int hashCode() {
            int result = 0;
            result = 31 * result + Objects.hashCode(server);
            return result;
        }

        @Override
        public String toString() {
            return "Holder[server=" + server + "]";
        }

        @Override
        public void close() {
            server.close();
        }
    }
}
