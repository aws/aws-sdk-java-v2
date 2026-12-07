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

package software.amazon.awssdk.http.nio.netty;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.netty.channel.Channel;
import io.netty.channel.ChannelException;
import io.netty.channel.ChannelFactory;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioSocketChannel;
import java.io.IOException;
import java.net.SocketException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import software.amazon.awssdk.http.EmptyPublisher;
import software.amazon.awssdk.http.RecordingResponseHandler;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.async.AsyncExecuteRequest;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;

public class NettyNioAsyncHttpClientSocketOpenFailureTest {
    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
                                                         .options(wireMockConfig().dynamicPort())
                                                         .build();

    private NioEventLoopGroup eventLoopGroup;
    private SdkAsyncHttpClient client;

    @BeforeEach
    public void setUp() {
        wireMock.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200).withHeader("Connection", "close")));
        eventLoopGroup = new NioEventLoopGroup(1);
        client = NettyNioAsyncHttpClient.builder()
                                        .eventLoopGroup(SdkEventLoopGroup.create(eventLoopGroup, failSecondSocketOpen()))
                                        .build();
    }

    @AfterEach
    public void tearDown() {
        client.close();
        eventLoopGroup.shutdownGracefully();
    }

    /**
     * The first request sets up the connection pool, and its response closes the connection, so the second request opens a
     * new socket. The failure is not injected on the pool's first connection because a synchronous failure there is only
     * reported at the acquire timeout (see {@code HttpOrHttp2ChannelPool#acquire0}).
     */
    @Test
    public void socketOpenFails_reportsIOExceptionWithOriginalCause() {
        execute().completeFuture().join();

        Throwable failure = catchThrowable(() -> execute().completeFuture().join());

        assertThat(failure).isInstanceOf(CompletionException.class);
        assertThat(failure.getCause()).isExactlyInstanceOf(IOException.class)
                                      .hasMessageContaining("Too many open files")
                                      .hasCauseExactlyInstanceOf(ChannelException.class)
                                      .hasRootCauseExactlyInstanceOf(SocketException.class);
    }

    private RecordingResponseHandler execute() {
        SdkHttpFullRequest request = SdkHttpFullRequest.builder()
                                                       .method(SdkHttpMethod.GET)
                                                       .protocol("http")
                                                       .host("localhost")
                                                       .port(wireMock.getPort())
                                                       .build();
        RecordingResponseHandler handler = new RecordingResponseHandler();
        client.execute(AsyncExecuteRequest.builder()
                                          .request(request)
                                          .requestContentPublisher(new EmptyPublisher())
                                          .responseHandler(handler)
                                          .build());
        return handler;
    }

    /**
     * Throws, on the second socket open only, the exception {@code NioSocketChannel} throws when a socket cannot be opened.
     */
    private static ChannelFactory<Channel> failSecondSocketOpen() {
        AtomicInteger socketOpens = new AtomicInteger();
        return () -> {
            if (socketOpens.incrementAndGet() == 2) {
                throw new ChannelException("Failed to open a socket.", new SocketException("Too many open files"));
            }
            return new NioSocketChannel();
        };
    }
}
