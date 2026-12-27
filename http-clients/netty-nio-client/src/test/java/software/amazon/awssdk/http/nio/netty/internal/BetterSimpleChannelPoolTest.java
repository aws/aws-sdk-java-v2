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

package software.amazon.awssdk.http.nio.netty.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultEventLoopGroup;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalServerChannel;
import io.netty.channel.pool.AbstractChannelPoolHandler;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BetterSimpleChannelPoolTest {
    private EventLoopGroup eventLoopGroup;
    private Channel serverChannel;

    @BeforeEach
    void setUp() {
        eventLoopGroup = new DefaultEventLoopGroup(1);
    }

    @AfterEach
    void tearDown() {
        if (serverChannel != null) {
            serverChannel.close().awaitUninterruptibly();
        }
        eventLoopGroup.shutdownGracefully().awaitUninterruptibly();
    }

    @Test
    void close_waitsForIdleConnectionToClose() {
        LocalAddress address = new LocalAddress("simple-pool-close-" + System.nanoTime());

        serverChannel = new ServerBootstrap()
                .group(eventLoopGroup)
                .channel(LocalServerChannel.class)
                .childHandler(new ChannelInboundHandlerAdapter())
                .bind(address)
                .syncUninterruptibly()
                .channel();

        Bootstrap bootstrap = new Bootstrap()
                .group(eventLoopGroup)
                .channel(LocalChannel.class)
                .remoteAddress(address);

        BetterSimpleChannelPool pool = new BetterSimpleChannelPool(
                bootstrap,
                new AbstractChannelPoolHandler() {
                    @Override
                    public void channelCreated(Channel channel) {
                        channel.pipeline().addLast(new DelayedCloseHandler());
                    }
                });

        Channel connection = pool.acquire().syncUninterruptibly().getNow();
        pool.release(connection).syncUninterruptibly();

        long start = System.nanoTime();
        pool.close();
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertThat(elapsedMillis).isGreaterThanOrEqualTo(500);
        assertThat(pool.closeFuture().join()).isTrue();
        assertThat(connection.closeFuture().isSuccess()).isTrue();
    }

    private static final class DelayedCloseHandler extends ChannelOutboundHandlerAdapter {
        @Override
        public void close(ChannelHandlerContext ctx, ChannelPromise promise) {
            ctx.executor().schedule(() -> ctx.close(promise), 750, TimeUnit.MILLISECONDS);
        }
    }
}
