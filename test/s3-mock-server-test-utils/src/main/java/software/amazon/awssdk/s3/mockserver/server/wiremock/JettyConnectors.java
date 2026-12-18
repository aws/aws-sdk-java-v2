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

package software.amazon.awssdk.s3.mockserver.server.wiremock;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class JettyConnectors {

    private JettyConnectors() {
    }

    static void bindAll(WireMockServer server, String host) {
        try {
            for (Object connector : connectors(server)) {
                connector.getClass().getMethod("setHost", String.class).invoke(connector, host);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot set the listening host of this WireMock's Jetty connectors: " + e, e);
        }
    }

    static List<String> hosts(WireMockServer server) {
        return each(server, "getHost");
    }

    static List<Integer> ports(WireMockServer server) {
        return each(server, "getLocalPort");
    }

    @SuppressWarnings("unchecked")
    private static <T> List<T> each(WireMockServer server, String getter) {
        try {
            List<T> values = new ArrayList<>();
            for (Object connector : connectors(server)) {
                values.add((T) connector.getClass().getMethod(getter).invoke(connector));
            }
            return Collections.unmodifiableList(values);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot read this WireMock's Jetty connectors: " + e, e);
        }
    }

    private static Object[] connectors(WireMockServer server) throws ReflectiveOperationException {
        Object jetty = JettyRequestListener.field(JettyRequestListener.field(server, "httpServer"), "jettyServer");
        return (Object[]) jetty.getClass().getMethod("getConnectors").invoke(jetty);
    }
}
