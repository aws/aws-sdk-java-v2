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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.netty.channel.Channel;
import io.netty.channel.ChannelFactory;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.IoHandler;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollDatagramChannel;
import io.netty.channel.epoll.EpollIoHandler;
import io.netty.channel.epoll.EpollSocketChannel;
import io.netty.channel.kqueue.KQueue;
import io.netty.channel.kqueue.KQueueDatagramChannel;
import io.netty.channel.kqueue.KQueueIoHandler;
import io.netty.channel.kqueue.KQueueSocketChannel;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalIoHandler;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.DatagramChannel;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.http.nio.netty.internal.DelegatingEventLoopGroup;

/**
 * Tests channel resolution for Netty 4.2 NIO, epoll, kqueue, io_uring, and delegated event loop groups, plus explicit
 * factory behavior for unknown handlers.
 */
public class Netty42IoHandlerDetectionTest {

    private static final String IO_URING_IO_HANDLER = "io.netty.channel.uring.IoUringIoHandler";

    private final List<EventLoopGroup> groups = new ArrayList<>();

    @AfterEach
    void tearDown() throws InterruptedException {
        for (EventLoopGroup group : groups) {
            assertThat(group.shutdownGracefully(0, 0, TimeUnit.SECONDS).await(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void create_withEpollGenericGroup_resolvesEpollChannels() {
        Assumptions.assumeTrue(Epoll.isAvailable(), "epoll is only available on Linux");

        SdkEventLoopGroup sdkGroup = SdkEventLoopGroup.create(genericGroup(EpollIoHandler.newFactory()));

        assertRegistersChannel(sdkGroup, sdkGroup.channelFactory(), EpollSocketChannel.class);
        assertRegistersChannel(sdkGroup, sdkGroup.datagramChannelFactory(), EpollDatagramChannel.class);
    }

    @Test
    void create_withKQueueGenericGroup_resolvesKQueueChannels() {
        Assumptions.assumeTrue(KQueue.isAvailable(), "kqueue is only available on macOS and BSD");

        SdkEventLoopGroup sdkGroup = SdkEventLoopGroup.create(genericGroup(KQueueIoHandler.newFactory()));

        assertRegistersChannel(sdkGroup, sdkGroup.channelFactory(), KQueueSocketChannel.class);
        assertRegistersChannel(sdkGroup, sdkGroup.datagramChannelFactory(), KQueueDatagramChannel.class);
    }

    @Test
    void create_withIoUringGenericGroup_resolvesIoUringChannelFactories() {
        Assumptions.assumeTrue(canLoad(IO_URING_IO_HANDLER), "io_uring classes need Java 9 or later");
        IoUringReportingGroup group = new IoUringReportingGroup();
        groups.add(group);

        SdkEventLoopGroup sdkGroup = SdkEventLoopGroup.create(group);

        assertThat(sdkGroup.channelFactory()).hasToString("ReflectiveChannelFactory(IoUringSocketChannel.class)");
        assertThat(sdkGroup.datagramChannelFactory()).hasToString("ReflectiveChannelFactory(IoUringDatagramChannel.class)");
    }

    @Test
    void create_withNioGenericGroup_checksIoHandlerTypeOnce() {
        CountingNioGroup group = new CountingNioGroup();
        groups.add(group);

        SdkEventLoopGroup sdkGroup = SdkEventLoopGroup.create(group);

        assertThat(group.isIoTypeCalls).hasValue(1);
        assertRegistersChannel(sdkGroup, sdkGroup.channelFactory(), NioSocketChannel.class);
        assertRegistersChannel(sdkGroup, sdkGroup.datagramChannelFactory(), NioDatagramChannel.class);
    }

    @Test
    void create_withDelegatingNioGenericGroup_resolvesNioChannels() {
        EventLoopGroup delegating = new DelegatingEventLoopGroup(genericGroup(NioIoHandler.newFactory())) {
        };

        SdkEventLoopGroup sdkGroup = SdkEventLoopGroup.create(delegating);

        assertRegistersChannel(sdkGroup, sdkGroup.channelFactory(), NioSocketChannel.class);
        assertRegistersChannel(sdkGroup, sdkGroup.datagramChannelFactory(), NioDatagramChannel.class);
    }

    @Test
    void create_withUnsupportedIoHandler_throwsWithExplicitFactoryGuidance() {
        EventLoopGroup localGroup = genericGroup(LocalIoHandler.newFactory());

        assertThatThrownBy(() -> SdkEventLoopGroup.create(localGroup))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Unknown event loop group : " + MultiThreadIoEventLoopGroup.class)
            .hasMessageContaining("SdkEventLoopGroup.create(EventLoopGroup, ChannelFactory, ChannelFactory)");
    }

    @Test
    void create_withUnsupportedIoHandlerAndSocketFactory_throwsFromDatagramResolution() {
        EventLoopGroup localGroup = genericGroup(LocalIoHandler.newFactory());

        assertThatThrownBy(() -> SdkEventLoopGroup.create(localGroup, LocalChannel::new))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("SdkEventLoopGroup.create(EventLoopGroup, ChannelFactory, ChannelFactory)");
    }

    @Test
    void create_withUnsupportedIoHandlerAndBothFactories_usesProvidedFactories() {
        EventLoopGroup localGroup = genericGroup(LocalIoHandler.newFactory());
        ChannelFactory<? extends Channel> socketChannelFactory = LocalChannel::new;
        ChannelFactory<? extends DatagramChannel> datagramChannelFactory = NioDatagramChannel::new;

        SdkEventLoopGroup sdkGroup = SdkEventLoopGroup.create(localGroup, socketChannelFactory, datagramChannelFactory);

        assertThat(sdkGroup.eventLoopGroup()).isSameAs(localGroup);
        assertThat(sdkGroup.channelFactory()).isSameAs(socketChannelFactory);
        assertThat(sdkGroup.datagramChannelFactory()).isSameAs(datagramChannelFactory);
    }

    private EventLoopGroup genericGroup(IoHandlerFactory ioHandlerFactory) {
        EventLoopGroup group = new MultiThreadIoEventLoopGroup(1, ioHandlerFactory);
        groups.add(group);
        return group;
    }

    private static void assertRegistersChannel(SdkEventLoopGroup sdkGroup, ChannelFactory<? extends Channel> factory,
                                               Class<?> expectedType) {
        Channel channel = factory.newChannel();
        assertThat(channel).isInstanceOf(expectedType);
        sdkGroup.eventLoopGroup().register(channel).syncUninterruptibly();
        channel.close().syncUninterruptibly();
    }

    private static boolean canLoad(String className) {
        try {
            Class.forName(className);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    // Runs NIO but reports the io_uring handler, so detection can be tested on hosts without io_uring.
    private static final class IoUringReportingGroup extends MultiThreadIoEventLoopGroup {
        private IoUringReportingGroup() {
            super(1, NioIoHandler.newFactory());
        }

        @Override
        public boolean isIoType(Class<? extends IoHandler> handlerType) {
            return IO_URING_IO_HANDLER.equals(handlerType.getName());
        }
    }

    private static final class CountingNioGroup extends MultiThreadIoEventLoopGroup {
        private final AtomicInteger isIoTypeCalls = new AtomicInteger();

        private CountingNioGroup() {
            super(1, NioIoHandler.newFactory());
        }

        @Override
        public boolean isIoType(Class<? extends IoHandler> handlerType) {
            isIoTypeCalls.incrementAndGet();
            return NioIoHandler.class.equals(handlerType);
        }
    }
}
