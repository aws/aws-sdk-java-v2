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

import io.netty.buffer.AdaptiveByteBufAllocator;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFactory;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioSocketChannel;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import software.amazon.awssdk.core.internal.http.async.SimpleHttpContentPublisher;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.http.async.AsyncExecuteRequest;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.http.async.SdkAsyncHttpResponseHandler;

/**
 * Observes the allocator on channels the SDK creates. The system property cases run in a child JVM because Netty reads
 * {@code io.netty.allocator.type} once, when {@link ByteBufAllocator#DEFAULT} initializes.
 */
class Netty42AllocatorTest {
    private static final String ALLOCATOR_PREFIX = "CHANNEL_ALLOCATOR=";

    @Test
    void channelAllocator_whenNoAllocatorConfigured_usesNettyAdaptiveDefault() throws Exception {
        assertThat(channelAllocatorInChildJvm()).isEqualTo(AdaptiveByteBufAllocator.class.getName());
    }

    @Test
    void channelAllocator_whenSystemPropertySelectsPooled_usesPooledAllocator() throws Exception {
        assertThat(channelAllocatorInChildJvm("-Dio.netty.allocator.type=pooled"))
            .isEqualTo(PooledByteBufAllocator.class.getName());
    }

    @Test
    void channelAllocator_whenChannelOptionSet_usesCustomerAllocator() throws Exception {
        ByteBufAllocator customerAllocator = new UnpooledByteBufAllocator(false);

        assertThat(channelAllocator(customerAllocator)).isSameAs(customerAllocator);
    }

    public static void main(String[] args) throws Exception {
        System.out.println(ALLOCATOR_PREFIX + channelAllocator(null).getClass().getName());
    }

    private static String channelAllocatorInChildJvm(String... jvmArgs) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(System.getProperty("java.home") + File.separator + "bin" + File.separator + "java");
        for (String jvmArg : jvmArgs) {
            command.add(jvmArg);
        }
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(Netty42AllocatorTest.class.getName());

        File outputFile = File.createTempFile("netty42-allocator", ".log");
        outputFile.deleteOnExit();
        Process process = new ProcessBuilder(command).redirectErrorStream(true)
                                                     .redirectOutput(outputFile)
                                                     .start();
        boolean exited = process.waitFor(60, TimeUnit.SECONDS);
        if (!exited) {
            process.destroyForcibly();
        }
        List<String> output = Files.readAllLines(outputFile.toPath(), StandardCharsets.UTF_8);
        assertThat(exited).as("child JVM exited within 60 seconds, output: %s", output).isTrue();
        assertThat(process.exitValue()).as("child JVM output: %s", output).isZero();

        return output.stream()
                     .filter(line -> line.startsWith(ALLOCATOR_PREFIX))
                     .map(line -> line.substring(ALLOCATOR_PREFIX.length()))
                     .findFirst()
                     .orElseThrow(() -> new AssertionError("No allocator line in child JVM output: " + output));
    }

    private static ByteBufAllocator channelAllocator(ByteBufAllocator customerAllocator) throws Exception {
        List<Channel> channels = new CopyOnWriteArrayList<>();
        ChannelFactory<NioSocketChannel> recordingFactory = () -> {
            NioSocketChannel channel = new NioSocketChannel();
            channels.add(channel);
            return channel;
        };
        EventLoopGroup group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());

        NettyNioAsyncHttpClient.Builder builder =
            NettyNioAsyncHttpClient.builder()
                                   .eventLoopGroup(SdkEventLoopGroup.create(group, recordingFactory))
                                   .connectionTimeout(Duration.ofSeconds(2));
        if (customerAllocator != null) {
            builder.putChannelOption(ChannelOption.ALLOCATOR, customerAllocator);
        }

        // The request targets a closed port. Bootstrap applies channel options before connecting, so the failed
        // connection still leaves a channel whose configured allocator can be read.
        try (SdkAsyncHttpClient client = builder.build()) {
            SdkHttpFullRequest request = SdkHttpFullRequest.builder()
                                                           .uri(URI.create("http://127.0.0.1:" + closedPort() + "/"))
                                                           .method(SdkHttpMethod.GET)
                                                           .build();
            client.execute(AsyncExecuteRequest.builder()
                                              .request(request)
                                              .requestContentPublisher(new SimpleHttpContentPublisher(request))
                                              .responseHandler(new IgnoringResponseHandler())
                                              .build())
                  .handle((ignored, error) -> null)
                  .get(30, TimeUnit.SECONDS);
        } finally {
            group.shutdownGracefully(0, 1, TimeUnit.SECONDS).await(10, TimeUnit.SECONDS);
        }

        assertThat(channels).isNotEmpty();
        return channels.get(0).config().getAllocator();
    }

    private static int closedPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    private static final class IgnoringResponseHandler implements SdkAsyncHttpResponseHandler {
        @Override
        public void onHeaders(SdkHttpResponse headers) {
        }

        @Override
        public void onStream(Publisher<ByteBuffer> stream) {
        }

        @Override
        public void onError(Throwable error) {
        }
    }
}
