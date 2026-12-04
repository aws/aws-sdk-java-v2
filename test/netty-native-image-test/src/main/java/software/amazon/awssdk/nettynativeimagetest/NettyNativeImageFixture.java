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

package software.amazon.awssdk.nettynativeimagetest;

import io.netty.channel.Channel;
import io.netty.channel.EventLoopGroup;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.reactivestreams.Publisher;
import software.amazon.awssdk.core.internal.http.async.SimpleHttpContentPublisher;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.http.async.AsyncExecuteRequest;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.http.async.SdkAsyncHttpResponseHandler;
import software.amazon.awssdk.http.async.SimpleSubscriber;
import software.amazon.awssdk.http.nio.netty.NettyNioAsyncHttpClient;
import software.amazon.awssdk.http.nio.netty.SdkEventLoopGroup;

/**
 * Checks shared by the Netty 4.1 and Netty 4.2 native image entry points. Each check throws on failure so the native
 * executable exits non-zero.
 */
public final class NettyNativeImageFixture {

    private NettyNativeImageFixture() {
    }

    public static void assertRegistersChannels(SdkEventLoopGroup sdkGroup, Class<?> socketType, Class<?> datagramType) {
        registerAndClose(sdkGroup.eventLoopGroup(), sdkGroup.channelFactory().newChannel(), socketType);
        registerAndClose(sdkGroup.eventLoopGroup(), sdkGroup.datagramChannelFactory().newChannel(), datagramType);
    }

    /**
     * Sends a GET to a loopback server through the client. The non-blocking DNS resolver is not used because
     * {@code DnsResolverLoader} cannot load the Netty DNS classes in a native image.
     */
    public static void assertRequestSucceeds(SdkEventLoopGroup sdkGroup) throws Exception {
        try (LoopbackHttpServer server = new LoopbackHttpServer();
             SdkAsyncHttpClient client = NettyNioAsyncHttpClient.builder()
                                                                .eventLoopGroup(sdkGroup)
                                                                .build()) {
            CompletableFuture<Integer> status = new CompletableFuture<>();
            SdkHttpFullRequest request = SdkHttpFullRequest.builder()
                                                           .uri(URI.create("http://localhost:" + server.port() + "/"))
                                                           .method(SdkHttpMethod.GET)
                                                           .putHeader("Host", "localhost")
                                                           .build();
            client.execute(AsyncExecuteRequest.builder()
                                              .request(request)
                                              .requestContentPublisher(new SimpleHttpContentPublisher(request))
                                              .responseHandler(new StatusCapturingHandler(status))
                                              .build())
                  .get(30, TimeUnit.SECONDS);
            int statusCode = status.get(30, TimeUnit.SECONDS);
            check(statusCode == 200, "Expected status 200 but got " + statusCode);
        }
    }

    public static void assertUnknownEventLoopGroupRejected(EventLoopGroup eventLoopGroup) {
        try {
            SdkEventLoopGroup.create(eventLoopGroup);
        } catch (IllegalArgumentException e) {
            check(e.getMessage().contains("Unknown event loop group"), "Unexpected message: " + e.getMessage());
            check(e.getMessage().contains("SdkEventLoopGroup.create(EventLoopGroup, ChannelFactory, ChannelFactory)"),
                  "Message does not point to the explicit factory overload: " + e.getMessage());
            return;
        }
        throw new IllegalStateException("Expected IllegalArgumentException for " + eventLoopGroup.getClass().getName());
    }

    public static void check(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }

    public static void shutdown(EventLoopGroup eventLoopGroup) throws InterruptedException {
        check(eventLoopGroup.shutdownGracefully(0, 0, TimeUnit.SECONDS).await(10, TimeUnit.SECONDS),
              "Event loop group did not shut down within 10 seconds");
    }

    private static void registerAndClose(EventLoopGroup eventLoopGroup, Channel channel, Class<?> expectedType) {
        check(expectedType.isInstance(channel),
              "Expected " + expectedType.getName() + " but created " + channel.getClass().getName());
        eventLoopGroup.register(channel).syncUninterruptibly();
        channel.close().syncUninterruptibly();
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
