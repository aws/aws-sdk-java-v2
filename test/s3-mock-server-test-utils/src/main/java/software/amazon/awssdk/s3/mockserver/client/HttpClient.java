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

import java.time.Duration;
import java.time.format.DateTimeParseException;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.http.apache5.Apache5HttpClient;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.http.crt.AwsCrtAsyncHttpClient;
import software.amazon.awssdk.http.crt.AwsCrtHttpClient;
import software.amazon.awssdk.http.nio.netty.NettyNioAsyncHttpClient;
import software.amazon.awssdk.http.nio.netty.SdkEventLoopGroup;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.s3.crt.S3CrtHttpConfiguration;
import software.amazon.awssdk.utils.SystemSetting;

public final class HttpClient {

    static final String NETTY_TLS_NEGOTIATION_TIMEOUT_PROPERTY = "mockserver.netty.tlsNegotiationTimeout";

    static final String NETTY_CONNECTION_ACQUISITION_TIMEOUT_PROPERTY = "mockserver.netty.connectionAcquisitionTimeout";

    public enum Type {
        APACHE("md/http#Apache ", false),
        APACHE5("md/http#Apache5", false),
        URL_CONNECTION("md/http#UrlConnection", false),
        AWS_CRT("md/http#AwsCommonRuntime", false),
        NETTY_NIO("md/http#NettyNio", true),
        AWS_CRT_ASYNC("md/http#AwsCommonRuntime", true),
        CRT_CREATE("md/http#s3crt", true);

        private final String userAgentToken;
        private final boolean async;

        Type(String userAgentToken, boolean async) {
            this.userAgentToken = userAgentToken;
            this.async = async;
        }

        public String userAgentToken() {
            return userAgentToken;
        }

        public boolean isAsync() {
            return async;
        }

        public ClientKind kind() {
            if (this == CRT_CREATE) {
                return ClientKind.CRT;
            }
            return async ? ClientKind.ASYNC : ClientKind.SYNC;
        }
    }

    private HttpClient() {
    }

    static Duration durationProperty(String property) {
        String value = propertySetting(property).getStringValue().orElse(null);
        if (value == null) {
            return null;
        }
        try {
            return Duration.parse(value);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(property + " is not an ISO-8601 duration: " + value, e);
        }
    }

    private static SystemSetting propertySetting(String property) {
        return new SystemSetting() {
            @Override
            public String property() {
                return property;
            }

            @Override
            public String environmentVariable() {
                return null;
            }

            @Override
            public String defaultValue() {
                return null;
            }
        };
    }

    public static void apply(ClientBuilder builder, Type type) {
        builder.setHttpType(type);
        if (builder.syncTransport() != null) {
            if (type.isAsync()) {
                throw new IllegalStateException("this builder's sync transport takes only a sync HTTP client type, not "
                        + type);
            }
            builder.client().httpClientBuilder(builder.syncTransport().apply(type));
            return;
        }
        if (builder.isMockTransport()) {
            if (type != Type.NETTY_NIO) {
                throw new IllegalStateException("the installed mock transport's server is reached by that transport"
                        + " alone, which stands in for " + Type.NETTY_NIO + ", not by " + type);
            }
            builder.setAsync(true);
            builder.asyncClient().httpClientBuilder(builder.mockTransportClient());
            return;
        }
        if (type == Type.CRT_CREATE) {
            builder.setAsync(true);
            builder.setCrtCreate(true);
            builder.crtClient().httpConfiguration(
                    S3CrtHttpConfiguration.builder()
                            .trustAllCertificatesEnabled(true)
                            .proxyConfiguration(LoopbackProxy.s3Crt(builder.proxyPort()))
                            .build());
        } else if (type.isAsync()) {
            builder.setAsync(true);
            builder.asyncClient().httpClientBuilder(TrustAllBuilder.async(asyncClientBuilder(type, builder.proxyPort(),
                    builder.nettyEventLoopThreads())));
        } else {
            builder.client().httpClientBuilder(TrustAllBuilder.sync(clientBuilder(type, builder.proxyPort())));
        }
    }

    private static SdkHttpClient.Builder<?> clientBuilder(Type type, int proxyPort) {
        switch (type) {
            case APACHE:
                return ApacheHttpClient.builder()
                        .proxyConfiguration(LoopbackProxy.apache(proxyPort));
            case APACHE5:
                return Apache5HttpClient.builder()
                        .proxyConfiguration(LoopbackProxy.apache5(proxyPort));
            case URL_CONNECTION:
                return UrlConnectionHttpClient.builder()
                        .proxyConfiguration(LoopbackProxy.urlConnection(proxyPort));
            case AWS_CRT:
                return AwsCrtHttpClient.builder()
                        .proxyConfiguration(LoopbackProxy.crt(proxyPort));
            default:
                throw new IllegalArgumentException("Not a sync HTTP client type: " + type);
        }
    }

    private static SdkAsyncHttpClient.Builder<?> asyncClientBuilder(Type type, int proxyPort, Integer nettyEventLoopThreads) {
        switch (type) {
            case NETTY_NIO:
                NettyNioAsyncHttpClient.Builder netty = NettyNioAsyncHttpClient.builder()
                        .proxyConfiguration(LoopbackProxy.netty(proxyPort));
                if (nettyEventLoopThreads != null) {
                    netty.eventLoopGroupBuilder(SdkEventLoopGroup.builder().numberOfThreads(nettyEventLoopThreads));
                }
                Duration tlsNegotiationTimeout = durationProperty(NETTY_TLS_NEGOTIATION_TIMEOUT_PROPERTY);
                if (tlsNegotiationTimeout != null) {
                    netty.tlsNegotiationTimeout(tlsNegotiationTimeout);
                }
                Duration acquisitionTimeout = durationProperty(NETTY_CONNECTION_ACQUISITION_TIMEOUT_PROPERTY);
                if (acquisitionTimeout != null) {
                    netty.connectionAcquisitionTimeout(acquisitionTimeout);
                }
                return netty;
            case AWS_CRT_ASYNC:
                return AwsCrtAsyncHttpClient.builder()
                        .proxyConfiguration(LoopbackProxy.crt(proxyPort));
            default:
                throw new IllegalArgumentException("Not an async HTTP client type: " + type);
        }
    }
}
