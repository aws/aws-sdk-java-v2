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
import io.netty.channel.DefaultEventLoopGroup;
import io.netty.channel.epoll.EpollDatagramChannel;
import io.netty.channel.epoll.EpollEventLoopGroup;
import io.netty.channel.epoll.EpollSocketChannel;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.oio.OioEventLoopGroup;
import io.netty.channel.socket.DatagramChannel;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.channel.socket.oio.OioDatagramChannel;
import io.netty.channel.socket.oio.OioSocketChannel;
import org.junit.Test;

public class SdkEventLoopGroupTest {

    @Test
    public void creatingUsingBuilder() {
        SdkEventLoopGroup sdkEventLoopGroup = SdkEventLoopGroup.builder().numberOfThreads(1).build();
        assertThat(sdkEventLoopGroup.channelFactory()).isNotNull();
        assertThat(sdkEventLoopGroup.datagramChannelFactory()).isNotNull();
        assertThat(sdkEventLoopGroup.eventLoopGroup()).isNotNull();
    }

    @Test
    public void creatingUsingStaticMethod_A() {
        SdkEventLoopGroup sdkEventLoopGroup = SdkEventLoopGroup.create(new NioEventLoopGroup(), NioSocketChannel::new);
        assertThat(sdkEventLoopGroup.channelFactory()).isNotNull();
        assertThat(sdkEventLoopGroup.datagramChannelFactory().newChannel()).isInstanceOf(NioDatagramChannel.class);
        assertThat(sdkEventLoopGroup.eventLoopGroup()).isNotNull();
    }

    @Test
    public void creatingUsingStaticMethod_B() {
        SdkEventLoopGroup sdkEventLoopGroup = SdkEventLoopGroup.create(new OioEventLoopGroup(), OioSocketChannel::new);
        assertThat(sdkEventLoopGroup.channelFactory()).isNotNull();
        assertThat(sdkEventLoopGroup.datagramChannelFactory()).isNotNull();
        assertThat(sdkEventLoopGroup.datagramChannelFactory().newChannel()).isInstanceOf(OioDatagramChannel.class);
        assertThat(sdkEventLoopGroup.eventLoopGroup()).isNotNull();
    }

    @Test
    public void notProvidingChannelFactory_channelFactoryResolved() {
        SdkEventLoopGroup sdkEventLoopGroup = SdkEventLoopGroup.create(new NioEventLoopGroup());

        assertThat(sdkEventLoopGroup.channelFactory()).isNotNull();
        assertThat(sdkEventLoopGroup.datagramChannelFactory().newChannel()).isInstanceOf(NioDatagramChannel.class);
    }

    @Test(expected = IllegalArgumentException.class)
    public void notProvidingChannelFactory_unknownEventLoopGroup() {
        SdkEventLoopGroup.create(new DefaultEventLoopGroup());
    }

    @Test
    public void create_withUnknownGroupAndSocketFactory_throwsWithExplicitFactoryGuidance() {
        assertThatThrownBy(() -> SdkEventLoopGroup.create(new DefaultEventLoopGroup(), NioSocketChannel::new))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Unknown event loop group")
            .hasMessageContaining("SdkEventLoopGroup.create(EventLoopGroup, ChannelFactory, ChannelFactory)");
    }

    @Test
    public void create_withUnknownGroupAndBothFactories_usesProvidedFactories() {
        DefaultEventLoopGroup eventLoopGroup = new DefaultEventLoopGroup();
        ChannelFactory<? extends Channel> socketChannelFactory = NioSocketChannel::new;
        ChannelFactory<? extends DatagramChannel> datagramChannelFactory = NioDatagramChannel::new;

        SdkEventLoopGroup sdkEventLoopGroup = SdkEventLoopGroup.create(eventLoopGroup, socketChannelFactory,
                                                                       datagramChannelFactory);

        assertThat(sdkEventLoopGroup.eventLoopGroup()).isSameAs(eventLoopGroup);
        assertThat(sdkEventLoopGroup.channelFactory()).isSameAs(socketChannelFactory);
        assertThat(sdkEventLoopGroup.datagramChannelFactory()).isSameAs(datagramChannelFactory);
    }

    @Test
    public void create_withKnownGroupAndBothFactories_usesProvidedFactories() {
        ChannelFactory<? extends DatagramChannel> datagramChannelFactory = NioDatagramChannel::new;

        SdkEventLoopGroup sdkEventLoopGroup = SdkEventLoopGroup.create(new NioEventLoopGroup(), NioSocketChannel::new,
                                                                       datagramChannelFactory);

        assertThat(sdkEventLoopGroup.datagramChannelFactory()).isSameAs(datagramChannelFactory);
    }

    @Test
    public void create_withNullEventLoopGroupAndBothFactories_throwsNullPointerException() {
        assertThatThrownBy(() -> SdkEventLoopGroup.create(null, NioSocketChannel::new, NioDatagramChannel::new))
            .isInstanceOf(NullPointerException.class)
            .hasMessage("eventLoopGroup must not be null.");
    }

    @Test
    public void create_withNullSocketChannelFactoryAndDatagramFactory_throwsNullPointerException() {
        assertThatThrownBy(() -> SdkEventLoopGroup.create(new DefaultEventLoopGroup(), null, NioDatagramChannel::new))
            .isInstanceOf(NullPointerException.class)
            .hasMessage("channelFactory must not be null.");
    }

    @Test
    public void create_withNullDatagramChannelFactory_throwsNullPointerException() {
        assertThatThrownBy(() -> SdkEventLoopGroup.create(new DefaultEventLoopGroup(), NioSocketChannel::new, null))
            .isInstanceOf(NullPointerException.class)
            .hasMessage("datagramChannelFactory must not be null.");
    }
}
