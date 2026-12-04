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
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.http.nio.netty.NettyNioAsyncHttpClientTestUtils.createProvider;
import static software.amazon.awssdk.http.nio.netty.NettyNioAsyncHttpClientTestUtils.createRequest;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFactory;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.DatagramChannel;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import java.net.URI;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.http.async.AsyncExecuteRequest;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;

class NettyNioAsyncHttpClientExplicitChannelFactoryTest {

    private WireMockServer mockServer;
    private EventLoopGroup eventLoopGroup;

    @BeforeEach
    void setUp() {
        mockServer = new WireMockServer(wireMockConfig().dynamicPort());
        mockServer.start();
        mockServer.stubFor(any(urlPathEqualTo("/")).willReturn(aResponse().withStatus(200)));
        eventLoopGroup = new NioEventLoopGroup(1);
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        mockServer.stop();
        eventLoopGroup.shutdownGracefully(0, 0, TimeUnit.SECONDS).await(5, TimeUnit.SECONDS);
    }

    @Test
    void execute_withExplicitFactoriesAndNonBlockingDns_usesBothSuppliedFactories() throws Exception {
        RecordingChannelFactory<Channel> socketChannelFactory = new RecordingChannelFactory<>(NioSocketChannel::new);
        RecordingChannelFactory<DatagramChannel> datagramChannelFactory = new RecordingChannelFactory<>(NioDatagramChannel::new);

        try (SdkAsyncHttpClient client =
                 NettyNioAsyncHttpClient.builder()
                                        .eventLoopGroup(SdkEventLoopGroup.create(eventLoopGroup, socketChannelFactory,
                                                                                 datagramChannelFactory))
                                        .useNonBlockingDnsResolver(true)
                                        .build()) {
            executeGet(client);
        }

        assertThat(socketChannelFactory.invocations()).isPositive();
        assertThat(datagramChannelFactory.invocations()).isPositive();
    }

    @Test
    void execute_withBuilderDatagramFactoryAndNonBlockingDns_usesSuppliedDatagramFactory() throws Exception {
        RecordingChannelFactory<DatagramChannel> datagramChannelFactory = new RecordingChannelFactory<>(NioDatagramChannel::new);
        SdkEventLoopGroup sdkEventLoopGroup = SdkEventLoopGroup.builder()
                                                               .numberOfThreads(1)
                                                               .datagramChannelFactory(datagramChannelFactory)
                                                               .build();

        try (SdkAsyncHttpClient client = NettyNioAsyncHttpClient.builder()
                                                                .eventLoopGroup(sdkEventLoopGroup)
                                                                .useNonBlockingDnsResolver(true)
                                                                .build()) {
            executeGet(client);
        } finally {
            sdkEventLoopGroup.eventLoopGroup().shutdownGracefully(0, 0, TimeUnit.SECONDS).await(5, TimeUnit.SECONDS);
        }

        assertThat(datagramChannelFactory.invocations()).isPositive();
    }

    private void executeGet(SdkAsyncHttpClient client) throws Exception {
        RecordingResponseHandler recorder = new RecordingResponseHandler();
        client.execute(AsyncExecuteRequest.builder()
                                          .request(createRequest(URI.create("http://localhost:" + mockServer.port())))
                                          .requestContentPublisher(createProvider(""))
                                          .responseHandler(recorder)
                                          .build());
        recorder.completeFuture.get(10, TimeUnit.SECONDS);
        assertThat(recorder.responses).singleElement().satisfies(r -> assertThat(r.statusCode()).isEqualTo(200));
    }

    private static final class RecordingChannelFactory<T extends Channel> implements ChannelFactory<T> {
        private final ChannelFactory<T> delegate;
        private final AtomicInteger invocations = new AtomicInteger();

        private RecordingChannelFactory(ChannelFactory<T> delegate) {
            this.delegate = delegate;
        }

        @Override
        public T newChannel() {
            invocations.incrementAndGet();
            return delegate.newChannel();
        }

        int invocations() {
            return invocations.get();
        }
    }
}
