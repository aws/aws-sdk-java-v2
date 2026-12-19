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
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFactory;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.IoHandle;
import io.netty.channel.IoHandler;
import io.netty.channel.IoHandlerContext;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.IoRegistration;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.DatagramChannel;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.util.concurrent.ThreadAwareExecutor;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import software.amazon.awssdk.core.internal.http.async.SimpleHttpContentPublisher;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.http.async.AsyncExecuteRequest;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.http.async.SdkAsyncHttpResponseHandler;
import software.amazon.awssdk.http.async.SimpleSubscriber;

/**
 * Tests channel resolution and request execution with Netty 4.2 generic event loop groups, including an IO handler the
 * SDK cannot identify.
 */
public class Netty42GenericEventLoopGroupTest {

    private EventLoopGroup group;
    private WireMockServer mockServer;

    @BeforeEach
    void setUp() {
        group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        if (mockServer != null) {
            mockServer.stop();
        }
        assertThat(group.shutdownGracefully(0, 0, TimeUnit.SECONDS).await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void create_withNioGenericGroup_resolvesNioSocketAndDatagramChannels() {
        SdkEventLoopGroup sdkGroup = SdkEventLoopGroup.create(group);

        assertRegistersChannel(sdkGroup.channelFactory().newChannel(), NioSocketChannel.class);
        assertRegistersChannel(sdkGroup.datagramChannelFactory().newChannel(), NioDatagramChannel.class);
    }

    @Test
    void create_withNioGenericGroupAndSocketFactory_resolvesNioDatagramChannel() {
        SdkEventLoopGroup sdkGroup = SdkEventLoopGroup.create(group, NioSocketChannel::new);

        assertRegistersChannel(sdkGroup.channelFactory().newChannel(), NioSocketChannel.class);
        assertRegistersChannel(sdkGroup.datagramChannelFactory().newChannel(), NioDatagramChannel.class);
    }

    @Test
    void execute_withNioGenericGroup_completesRequest() throws Exception {
        startMockServer();
        try (SdkAsyncHttpClient client = NettyNioAsyncHttpClient.builder()
                                                                .eventLoopGroup(SdkEventLoopGroup.create(group))
                                                                .build()) {
            assertThat(executeGet(client)).isEqualTo(200);
        }
    }

    @Test
    void execute_withUndetectableIoHandlerAndExplicitFactories_usesSuppliedFactories() throws Exception {
        startMockServer();
        EventLoopGroup customGroup =
            new MultiThreadIoEventLoopGroup(1, new ForwardingIoHandlerFactory(NioIoHandler.newFactory()));
        RecordingChannelFactory<Channel> socketChannelFactory = new RecordingChannelFactory<>(NioSocketChannel::new);
        RecordingChannelFactory<DatagramChannel> datagramChannelFactory = new RecordingChannelFactory<>(NioDatagramChannel::new);
        try {
            assertThatThrownBy(() -> SdkEventLoopGroup.create(customGroup))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown event loop group");

            try (SdkAsyncHttpClient client =
                     NettyNioAsyncHttpClient.builder()
                                            .eventLoopGroup(SdkEventLoopGroup.create(customGroup, socketChannelFactory,
                                                                                     datagramChannelFactory))
                                            .useNonBlockingDnsResolver(true)
                                            .build()) {
                assertThat(executeGet(client)).isEqualTo(200);
            }

            assertThat(socketChannelFactory.invocations()).isPositive();
            assertThat(datagramChannelFactory.invocations()).isPositive();
        } finally {
            assertThat(customGroup.shutdownGracefully(0, 0, TimeUnit.SECONDS).await(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private void startMockServer() {
        mockServer = new WireMockServer(wireMockConfig().bindAddress("localhost").dynamicPort());
        mockServer.start();
        mockServer.stubFor(get(urlPathEqualTo("/")).willReturn(aResponse().withStatus(200)));
    }

    private int executeGet(SdkAsyncHttpClient client) throws Exception {
        CompletableFuture<Integer> status = new CompletableFuture<>();
        SdkHttpFullRequest request = SdkHttpFullRequest.builder()
                                                       .uri(URI.create("http://localhost:" + mockServer.port() + "/"))
                                                       .method(SdkHttpMethod.GET)
                                                       .putHeader("Host", "localhost")
                                                       .build();

        client.execute(AsyncExecuteRequest.builder()
                                          .request(request)
                                          .requestContentPublisher(new SimpleHttpContentPublisher(request))
                                          .responseHandler(new StatusCapturingHandler(status))
                                          .build())
              .get(10, TimeUnit.SECONDS);

        return status.get(10, TimeUnit.SECONDS);
    }

    private void assertRegistersChannel(Channel channel, Class<?> expectedType) {
        assertThat(channel).isInstanceOf(expectedType);
        group.register(channel).syncUninterruptibly();
        channel.close().syncUninterruptibly();
    }

    private void assertRegistersChannel(DatagramChannel channel, Class<?> expectedType) {
        assertRegistersChannel((Channel) channel, expectedType);
    }

    /**
     * Wraps another IO handler so the group does real IO while {@code isIoType} cannot identify the transport.
     */
    private static final class ForwardingIoHandlerFactory implements IoHandlerFactory {
        private final IoHandlerFactory delegate;

        private ForwardingIoHandlerFactory(IoHandlerFactory delegate) {
            this.delegate = delegate;
        }

        @Override
        public IoHandler newHandler(ThreadAwareExecutor executor) {
            IoHandler handler = delegate.newHandler(executor);
            return new IoHandler() {
                @Override
                public void initialize() {
                    handler.initialize();
                }

                @Override
                public int run(IoHandlerContext context) {
                    return handler.run(context);
                }

                @Override
                public void prepareToDestroy() {
                    handler.prepareToDestroy();
                }

                @Override
                public void destroy() {
                    handler.destroy();
                }

                @Override
                public IoRegistration register(IoHandle handle) throws Exception {
                    return handler.register(handle);
                }

                @Override
                public void wakeup() {
                    handler.wakeup();
                }

                @Override
                public boolean isCompatible(Class<? extends IoHandle> handleType) {
                    return handler.isCompatible(handleType);
                }
            };
        }

        @Override
        public boolean isChangingThreadSupported() {
            return delegate.isChangingThreadSupported();
        }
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

    private static final class StatusCapturingHandler implements SdkAsyncHttpResponseHandler {
        private final CompletableFuture<Integer> status;

        private StatusCapturingHandler(CompletableFuture<Integer> status) {
            this.status = status;
        }

        @Override
        public void onHeaders(SdkHttpResponse headers) {
            status.complete(headers.statusCode());
        }

        @Override
        public void onStream(Publisher<ByteBuffer> stream) {
            stream.subscribe(new SimpleSubscriber(byteBuffer -> { }));
        }

        @Override
        public void onError(Throwable error) {
            status.completeExceptionally(error);
        }
    }
}
