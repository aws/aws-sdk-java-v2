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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.util.SelfSignedCertificate;
import io.netty.util.ReferenceCountUtil;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.TrustManagerFactory;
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
 * Tests that the client checks the server hostname during the TLS handshake on Netty 4.2.
 */
public class Netty42HostnameVerificationTest {

    private EventLoopGroup serverGroup;
    private Channel serverChannel;
    private SelfSignedCertificate certificate;
    private SslContext serverSslContext;

    @BeforeEach
    void setUp() {
        serverGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        try {
            if (serverChannel != null) {
                assertThat(serverChannel.close().await(5, TimeUnit.SECONDS)).isTrue();
            }
        } finally {
            try {
                assertThat(serverGroup.shutdownGracefully(0, 0, TimeUnit.SECONDS).await(5, TimeUnit.SECONDS)).isTrue();
            } finally {
                ReferenceCountUtil.safeRelease(serverSslContext);
                if (certificate != null) {
                    certificate.delete();
                }
            }
        }
    }

    @Test
    void execute_whenTrustedCertificateMatchesHost_succeeds() throws Exception {
        certificate = new SelfSignedCertificate("localhost");
        startServer(certificate);

        CompletableFuture<Integer> status = new CompletableFuture<>();
        try (SdkAsyncHttpClient client = clientTrusting(certificate)) {
            executeGet(client, status).get(10, TimeUnit.SECONDS);
        }

        assertThat(status).isCompletedWithValue(200);
    }

    @Test
    void execute_whenTrustedCertificateIsForAnotherHost_failsHandshake() throws Exception {
        certificate = new SelfSignedCertificate("wrong.example");
        startServer(certificate);

        Throwable thrown;
        try (SdkAsyncHttpClient client = clientTrusting(certificate)) {
            thrown = catchThrowable(() -> executeGet(client, new CompletableFuture<>()).get(10, TimeUnit.SECONDS));
        }

        assertThat(causalChain(thrown)).hasAtLeastOneElementOfType(SSLHandshakeException.class);
        assertThat(thrown).hasRootCauseInstanceOf(CertificateException.class)
                          .rootCause()
                          .hasMessageContaining("localhost");
    }

    private void startServer(SelfSignedCertificate certificate) throws Exception {
        serverSslContext = SslContextBuilder.forServer(certificate.certificate(), certificate.privateKey()).build();
        serverChannel = new ServerBootstrap()
            .group(serverGroup)
            .channel(NioServerSocketChannel.class)
            .childHandler(new ChannelInitializer<Channel>() {
                @Override
                protected void initChannel(Channel ch) {
                    ch.pipeline().addLast(serverSslContext.newHandler(ch.alloc()),
                                          new HttpServerCodec(),
                                          new OkResponder());
                }
            })
            .bind(InetAddress.getLoopbackAddress(), 0)
            .sync()
            .channel();
    }

    private static SdkAsyncHttpClient clientTrusting(SelfSignedCertificate certificate) throws Exception {
        KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
        trustStore.load(null, null);
        trustStore.setCertificateEntry("server", certificate.cert());
        TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagerFactory.init(trustStore);
        return NettyNioAsyncHttpClient.builder()
                                      .tlsTrustManagersProvider(trustManagerFactory::getTrustManagers)
                                      .build();
    }

    private CompletableFuture<Void> executeGet(SdkAsyncHttpClient client, CompletableFuture<Integer> status) {
        int port = ((InetSocketAddress) serverChannel.localAddress()).getPort();
        SdkHttpFullRequest request = SdkHttpFullRequest.builder()
                                                       .uri(URI.create("https://localhost:" + port + "/"))
                                                       .method(SdkHttpMethod.GET)
                                                       .putHeader("Host", "localhost")
                                                       .build();
        return client.execute(AsyncExecuteRequest.builder()
                                                 .request(request)
                                                 .requestContentPublisher(new SimpleHttpContentPublisher(request))
                                                 .responseHandler(new StatusCapturingHandler(status))
                                                 .build());
    }

    private static List<Throwable> causalChain(Throwable thrown) {
        List<Throwable> chain = new ArrayList<>();
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            chain.add(t);
        }
        return chain;
    }

    private static final class OkResponder extends SimpleChannelInboundHandler<HttpObject> {
        @Override
        protected void channelRead0(ChannelHandlerContext ctx, HttpObject msg) {
            if (msg instanceof LastHttpContent) {
                FullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
                response.headers().set(HttpHeaderNames.CONTENT_LENGTH, 0);
                ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
            }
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
