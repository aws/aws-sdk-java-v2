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

package software.amazon.awssdk.http.nio.netty.internal.utils;

import static software.amazon.awssdk.utils.FunctionalUtils.invokeSafely;

import io.netty.channel.Channel;
import io.netty.channel.ChannelFactory;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.ReflectiveChannelFactory;
import io.netty.channel.epoll.EpollDatagramChannel;
import io.netty.channel.epoll.EpollEventLoopGroup;
import io.netty.channel.epoll.EpollSocketChannel;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.DatagramChannel;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.http.nio.netty.internal.DelegatingEventLoopGroup;

@SdkInternalApi
public final class ChannelResolver {

    private static final Map<String, String> KNOWN_EL_GROUPS_SOCKET_CHANNELS = new HashMap<>();
    private static final Map<String, String> KNOWN_EL_GROUPS_DATAGRAM_CHANNELS = new HashMap<>();

    static {
        KNOWN_EL_GROUPS_SOCKET_CHANNELS.put("io.netty.channel.kqueue.KQueueEventLoopGroup",
                                            "io.netty.channel.kqueue.KQueueSocketChannel");
        KNOWN_EL_GROUPS_SOCKET_CHANNELS.put("io.netty.channel.oio.OioEventLoopGroup",
                                            "io.netty.channel.socket.oio.OioSocketChannel");

        KNOWN_EL_GROUPS_DATAGRAM_CHANNELS.put("io.netty.channel.kqueue.KQueueEventLoopGroup",
                                              "io.netty.channel.kqueue.KQueueDatagramChannel");
        KNOWN_EL_GROUPS_DATAGRAM_CHANNELS.put("io.netty.channel.oio.OioEventLoopGroup",
                                              "io.netty.channel.socket.oio.OioDatagramChannel");
    }

    private ChannelResolver() {
    }

    /**
     * Attempts to determine the {@link ChannelFactory} class that corresponds to the given
     * event loop group.
     *
     * @param eventLoopGroup the event loop group to determine the {@link ChannelFactory} for
     * @return A {@link ChannelFactory} instance for the given event loop group.
     */
    @SuppressWarnings("unchecked")
    public static ChannelFactory<? extends Channel> resolveSocketChannelFactory(EventLoopGroup eventLoopGroup) {
        if (eventLoopGroup instanceof DelegatingEventLoopGroup) {
            return resolveSocketChannelFactory(((DelegatingEventLoopGroup) eventLoopGroup).getDelegate());
        }

        if (eventLoopGroup instanceof NioEventLoopGroup) {
            return NioSocketChannel::new;
        }
        if (eventLoopGroup instanceof EpollEventLoopGroup) {
            return EpollSocketChannel::new;
        }

        String socketFqcn = KNOWN_EL_GROUPS_SOCKET_CHANNELS.get(eventLoopGroup.getClass().getName());
        if (socketFqcn != null) {
            return invokeSafely(() -> new ReflectiveChannelFactory(Class.forName(socketFqcn)));
        }

        IoTransport ioTransport = detectIoTransport(eventLoopGroup);
        if (ioTransport == null) {
            throw unknownEventLoopGroup(eventLoopGroup);
        }

        switch (ioTransport) {
            case NIO:
                return NioSocketChannel::new;
            case EPOLL:
                return EpollSocketChannel::new;
            case KQUEUE:
                return invokeSafely(() -> new ReflectiveChannelFactory(
                    Class.forName("io.netty.channel.kqueue.KQueueSocketChannel")));
            default:
                throw unknownEventLoopGroup(eventLoopGroup);
        }
    }

    /**
     * Attempts to determine the {@link ChannelFactory} class for datagram channels that corresponds to the given
     * event loop group.
     *
     * @param eventLoopGroup the event loop group to determine the {@link ChannelFactory} for
     * @return A {@link ChannelFactory} instance for the given event loop group.
     */
    @SuppressWarnings("unchecked")
    public static ChannelFactory<? extends DatagramChannel> resolveDatagramChannelFactory(EventLoopGroup eventLoopGroup) {
        if (eventLoopGroup instanceof DelegatingEventLoopGroup) {
            return resolveDatagramChannelFactory(((DelegatingEventLoopGroup) eventLoopGroup).getDelegate());
        }

        if (eventLoopGroup instanceof NioEventLoopGroup) {
            return NioDatagramChannel::new;
        }
        if (eventLoopGroup instanceof EpollEventLoopGroup) {
            return EpollDatagramChannel::new;
        }

        String datagramFqcn = KNOWN_EL_GROUPS_DATAGRAM_CHANNELS.get(eventLoopGroup.getClass().getName());
        if (datagramFqcn != null) {
            return invokeSafely(() -> new ReflectiveChannelFactory(Class.forName(datagramFqcn)));
        }

        IoTransport ioTransport = detectIoTransport(eventLoopGroup);
        if (ioTransport == null) {
            throw unknownEventLoopGroup(eventLoopGroup);
        }

        switch (ioTransport) {
            case NIO:
                return NioDatagramChannel::new;
            case EPOLL:
                return EpollDatagramChannel::new;
            case KQUEUE:
                return invokeSafely(() -> new ReflectiveChannelFactory(
                    Class.forName("io.netty.channel.kqueue.KQueueDatagramChannel")));
            default:
                throw unknownEventLoopGroup(eventLoopGroup);
        }
    }

    /**
     * Identifies the transport of a Netty 4.2 {@code IoEventLoopGroup} from its IO handler type. Returns null on Netty 4.1,
     * for groups that are not an {@code IoEventLoopGroup}, and for IO handlers other than NIO, epoll, and kqueue.
     *
     * <p>Netty 4.2-only types are reached reflectively so this class still compiles and runs against Netty 4.1. Each class
     * name is a constant string at its {@code Class.forName} call, and {@code getMethod} runs on the class loaded in the same
     * method, so that GraalVM native-image can resolve both at build time and Maven Shade can relocate the names in the
     * bundle.
     */
    private static IoTransport detectIoTransport(EventLoopGroup eventLoopGroup) {
        Class<?> ioEventLoopGroupType;
        Method isIoType;
        try {
            ioEventLoopGroupType = Class.forName("io.netty.channel.IoEventLoopGroup");
            isIoType = ioEventLoopGroupType.getMethod("isIoType", Class.class);
        } catch (ClassNotFoundException | NoSuchMethodException | LinkageError e) {
            return null;
        }
        if (!ioEventLoopGroupType.isInstance(eventLoopGroup)) {
            return null;
        }

        if (isIoType(eventLoopGroup, isIoType,
                     loadClassOrNull(() -> Class.forName("io.netty.channel.nio.NioIoHandler")))) {
            return IoTransport.NIO;
        }
        if (isIoType(eventLoopGroup, isIoType,
                     loadClassOrNull(() -> Class.forName("io.netty.channel.epoll.EpollIoHandler")))) {
            return IoTransport.EPOLL;
        }
        if (isIoType(eventLoopGroup, isIoType,
                     loadClassOrNull(() -> Class.forName("io.netty.channel.kqueue.KQueueIoHandler")))) {
            return IoTransport.KQUEUE;
        }
        return null;
    }

    private static boolean isIoType(EventLoopGroup eventLoopGroup, Method isIoType, Class<?> ioHandlerType) {
        if (ioHandlerType == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(isIoType.invoke(eventLoopGroup, ioHandlerType));
        } catch (IllegalAccessException | InvocationTargetException | IllegalArgumentException e) {
            return false;
        }
    }

    private static Class<?> loadClassOrNull(ClassLoadingSupplier supplier) {
        try {
            return supplier.load();
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static IllegalArgumentException unknownEventLoopGroup(EventLoopGroup eventLoopGroup) {
        return new IllegalArgumentException("Unknown event loop group : " + eventLoopGroup.getClass()
                                            + ". Use SdkEventLoopGroup.create(EventLoopGroup, ChannelFactory, ChannelFactory) to "
                                            + "provide the socket and datagram channel factories for this event loop group.");
    }

    private enum IoTransport {
        NIO,
        EPOLL,
        KQUEUE
    }

    @FunctionalInterface
    private interface ClassLoadingSupplier {
        Class<?> load() throws ClassNotFoundException;
    }
}
