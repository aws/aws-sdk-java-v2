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

import java.net.URI;
import java.util.Collections;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.services.s3.crt.S3CrtProxyConfiguration;

public final class LoopbackProxy {

    private LoopbackProxy() {
    }

    private static URI endpoint(int port) {
        return URI.create("http://" + S3Server.HOST + ":" + port);
    }

    public static software.amazon.awssdk.http.apache.ProxyConfiguration apache(int port) {
        return software.amazon.awssdk.http.apache.ProxyConfiguration.builder()
                .endpoint(endpoint(port))
                .useSystemPropertyValues(false)
                .useEnvironmentVariableValues(false)
                .nonProxyHosts(Collections.emptySet())
                .build();
    }

    public static software.amazon.awssdk.http.apache5.ProxyConfiguration apache5(int port) {
        return software.amazon.awssdk.http.apache5.ProxyConfiguration.builder()
                .endpoint(endpoint(port))
                .useSystemPropertyValues(false)
                .useEnvironmentVariableValues(false)
                .nonProxyHosts(Collections.emptySet())
                .build();
    }

    public static software.amazon.awssdk.http.urlconnection.ProxyConfiguration urlConnection(int port) {
        return software.amazon.awssdk.http.urlconnection.ProxyConfiguration.builder()
                .endpoint(endpoint(port))
                .useSystemPropertyValues(false)
                .useEnvironmentVariablesValues(false)
                .nonProxyHosts(Collections.emptySet())
                .build();
    }

    public static software.amazon.awssdk.http.crt.ProxyConfiguration crt(int port) {
        return software.amazon.awssdk.http.crt.ProxyConfiguration.builder()
                .host(S3Server.HOST)
                .port(port)
                .scheme("http")
                .useSystemPropertyValues(false)
                .useEnvironmentVariableValues(false)
                .nonProxyHosts(Collections.emptySet())
                .build();
    }

    public static software.amazon.awssdk.http.nio.netty.ProxyConfiguration netty(int port) {
        return software.amazon.awssdk.http.nio.netty.ProxyConfiguration.builder()
                .host(S3Server.HOST)
                .port(port)
                .scheme("http")
                .useSystemPropertyValues(false)
                .useEnvironmentVariableValues(false)
                .nonProxyHosts(Collections.emptySet())
                .build();
    }

    public static S3CrtProxyConfiguration s3Crt(int port) {
        return S3CrtProxyConfiguration.builder()
                .host(S3Server.HOST)
                .port(port)
                .scheme("http")
                .useSystemPropertyValues(false)
                .useEnvironmentVariableValues(false)
                .build();
    }
}
