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

package software.amazon.awssdk.http.nio.netty.fault;

import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.http.nio.netty.NettyNioAsyncHttpClientTestUtils.createRequest;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.ServerSocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http2.DefaultHttp2DataFrame;
import io.netty.handler.codec.http2.DefaultHttp2Headers;
import io.netty.handler.codec.http2.DefaultHttp2HeadersFrame;
import io.netty.handler.codec.http2.DefaultHttp2ResetFrame;
import io.netty.handler.codec.http2.Http2FrameCodecBuilder;
import io.netty.handler.codec.http2.Http2HeadersFrame;
import io.netty.handler.codec.http2.Http2MultiplexHandler;
import io.netty.handler.codec.http2.Http2StreamFrame;
import io.reactivex.Flowable;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import software.amazon.awssdk.http.EmptyPublisher;
import software.amazon.awssdk.http.Protocol;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.http.async.AsyncExecuteRequest;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.http.async.SdkAsyncHttpResponseHandler;
import software.amazon.awssdk.http.async.SdkHttpContentPublisher;
import software.amazon.awssdk.http.nio.netty.NettyNioAsyncHttpClient;

/**
 * Testing the scenario where the h2 server resets a stream, before and after the end of the response.
 */
public class H2StreamResetTest {
    private static final int FRAME_COUNT = 3;
    // The maximum frame size, because Netty merges smaller frames.
    private static final int FRAME_BYTES = 16_384;

    private final Server server = new Server();
    private SdkAsyncHttpClient netty;

    @BeforeEach
    public void setup() throws Exception {
        server.init();
        netty = NettyNioAsyncHttpClient.builder().protocol(Protocol.HTTP2).build();
    }

    @AfterEach
    public void teardown() {
        netty.close();
        server.shutdown();
    }

    @ParameterizedTest
    @CsvSource({"0, NO_ERROR(0)", "2, INTERNAL_ERROR(2)", "8, CANCEL(8)", "99, (99)"})
    public void streamResetBeforeEndOfResponse_shouldFailWithIoException(long errorCode, String expectedMessage) {
        Response response = send("/reset-midway/" + errorCode, 0);

        assertThat(response.execute).failsWithin(5, TimeUnit.SECONDS)
                                    .withThrowableOfType(ExecutionException.class)
                                    .withCauseInstanceOf(IOException.class)
                                    .withMessageContaining("reset the HTTP/2 stream before the end of the response")
                                    .withMessageContaining(expectedMessage);
        assertThat(response.bodyCompleted).failsWithin(5, TimeUnit.SECONDS)
                                          .withThrowableOfType(ExecutionException.class)
                                          .withCauseInstanceOf(IOException.class);
    }

    /**
     * RFC 9113 section 8.1: a server may send RST_STREAM after a complete response, and the client must not discard it.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/reset-after-data/0", "/reset-after-data/8", "/reset-after-headers/0"})
    public void streamResetAfterEndOfResponse_shouldSucceed(String path) {
        Response response = send(path, 0);

        assertThat(response.execute).succeedsWithin(5, TimeUnit.SECONDS);
        assertThat(response.bodyCompleted).succeedsWithin(5, TimeUnit.SECONDS);
        assertThat(response.bodyBytes).hasValue(path.startsWith("/reset-after-data") ? FRAME_COUNT * FRAME_BYTES : 0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/reset-after-data/0", "/reset-after-headers/0"})
    public void streamResetAfterEndOfResponse_requestStillUploading_shouldReceiveWholeBody(String path) {
        Response response = send(path, 50, new UnfinishedUpload());

        assertThat(response.execute).succeedsWithin(5, TimeUnit.SECONDS);
        assertThat(response.bodyCompleted).succeedsWithin(5, TimeUnit.SECONDS);
        assertThat(response.bodyBytes).hasValue(path.startsWith("/reset-after-data") ? FRAME_COUNT * FRAME_BYTES : 0);
    }

    @Test
    public void streamResetBeforeEndOfResponse_newRequestShouldReuseConnection() {
        assertThat(send("/reset-midway/2", 0).execute).failsWithin(5, TimeUnit.SECONDS);

        assertThat(send("/reset-after-data/0", 0).execute).succeedsWithin(5, TimeUnit.SECONDS);
        assertThat(server.connectionCount).hasValue(1);
    }

    private Response send(String path, long delayPerFrameMillis) {
        return send(path, delayPerFrameMillis, new EmptyPublisher());
    }

    private Response send(String path, long delayPerFrameMillis, SdkHttpContentPublisher requestBody) {
        Response response = new Response(delayPerFrameMillis);
        URI uri = URI.create("http://localhost:" + server.port());
        SdkHttpFullRequest request = createRequest(uri, path, null, SdkHttpMethod.POST, Collections.emptyMap());
        response.execute = netty.execute(AsyncExecuteRequest.builder()
                                                            .request(request)
                                                            .requestContentPublisher(requestBody)
                                                            .responseHandler(response)
                                                            .build());
        return response;
    }

    private static final class Response implements SdkAsyncHttpResponseHandler {
        private final long delayPerFrameMillis;
        private final AtomicInteger bodyBytes = new AtomicInteger();
        private final CompletableFuture<Void> bodyCompleted = new CompletableFuture<>();
        private CompletableFuture<Void> execute;

        private Response(long delayPerFrameMillis) {
            this.delayPerFrameMillis = delayPerFrameMillis;
        }

        @Override
        public void onHeaders(SdkHttpResponse headers) {
        }

        @Override
        public void onStream(Publisher<ByteBuffer> stream) {
            Flowable.fromPublisher(stream)
                    .concatMap(b -> Flowable.just(b).delay(delayPerFrameMillis, TimeUnit.MILLISECONDS), 1)
                    .subscribe(b -> bodyBytes.addAndGet(b.remaining()), bodyCompleted::completeExceptionally,
                               () -> bodyCompleted.complete(null));
        }

        @Override
        public void onError(Throwable error) {
        }
    }

    /**
     * Writes more than the server's flow control window and never completes.
     */
    private static final class UnfinishedUpload implements SdkHttpContentPublisher {
        @Override
        public Optional<Long> contentLength() {
            return Optional.of(1_000_000L);
        }

        @Override
        public void subscribe(Subscriber<? super ByteBuffer> subscriber) {
            Flowable.just(ByteBuffer.wrap(new byte[200_000])).concatWith(Flowable.never()).subscribe(subscriber);
        }
    }

    /**
     * Resets every stream with the error code at the end of the path.
     */
    private static final class Server extends ChannelInitializer<Channel> {
        private final NioEventLoopGroup group = new NioEventLoopGroup();
        private final AtomicInteger connectionCount = new AtomicInteger();
        private ServerSocketChannel serverSocket;

        void init() throws Exception {
            serverSocket = (ServerSocketChannel) new ServerBootstrap().channel(NioServerSocketChannel.class)
                                                                      .group(group)
                                                                      .childHandler(this)
                                                                      .bind(0).sync().channel();
        }

        void shutdown() {
            group.shutdownGracefully(0, 1, TimeUnit.SECONDS).awaitUninterruptibly(10, TimeUnit.SECONDS);
        }

        int port() {
            return serverSocket.localAddress().getPort();
        }

        @Override
        protected void initChannel(Channel ch) {
            connectionCount.incrementAndGet();
            ch.pipeline().addLast(Http2FrameCodecBuilder.forServer().build(),
                                  new Http2MultiplexHandler(new ChannelInitializer<Channel>() {
                                      @Override
                                      protected void initChannel(Channel stream) {
                                          stream.pipeline().addLast(new StreamHandler());
                                      }
                                  }));
        }
    }

    private static final class StreamHandler extends SimpleChannelInboundHandler<Http2StreamFrame> {
        @Override
        protected void channelRead0(ChannelHandlerContext ctx, Http2StreamFrame frame) {
            if (!(frame instanceof Http2HeadersFrame)) {
                return;
            }
            String path = ((Http2HeadersFrame) frame).headers().path().toString();
            boolean endAfterHeaders = path.startsWith("/reset-after-headers");
            boolean endAfterData = path.startsWith("/reset-after-data");

            ctx.write(new DefaultHttp2HeadersFrame(new DefaultHttp2Headers().status("200"), endAfterHeaders));
            for (int i = 1; i <= FRAME_COUNT && !endAfterHeaders; i++) {
                ctx.write(new DefaultHttp2DataFrame(Unpooled.wrappedBuffer(new byte[FRAME_BYTES]),
                                                    endAfterData && i == FRAME_COUNT));
            }
            ctx.flush();
            // Later, because Netty sends the frames above after this method returns, and a reset discards unsent frames.
            long errorCode = Long.parseLong(path.substring(path.lastIndexOf('/') + 1));
            ctx.executor().execute(() -> ctx.writeAndFlush(new DefaultHttp2ResetFrame(errorCode)));
        }
    }
}
