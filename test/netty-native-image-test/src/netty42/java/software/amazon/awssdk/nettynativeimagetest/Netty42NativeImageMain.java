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

import static software.amazon.awssdk.nettynativeimagetest.NettyNativeImageTestUtils.assertRegistersChannels;
import static software.amazon.awssdk.nettynativeimagetest.NettyNativeImageTestUtils.assertRequestSucceeds;
import static software.amazon.awssdk.nettynativeimagetest.NettyNativeImageTestUtils.assertUnknownEventLoopGroupRejected;
import static software.amazon.awssdk.nettynativeimagetest.NettyNativeImageTestUtils.check;
import static software.amazon.awssdk.nettynativeimagetest.NettyNativeImageTestUtils.shutdown;

import io.netty.channel.EventLoopGroup;
import io.netty.channel.IoEventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.local.LocalIoHandler;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import software.amazon.awssdk.http.nio.netty.SdkEventLoopGroup;

/**
 * Runs Netty 4.2 native-image checks.
 */
public final class Netty42NativeImageMain {

    private Netty42NativeImageMain() {
    }

    public static void main(String[] args) {
        try {
            run();
            System.out.println("Netty 4.2 native image checks passed");
            System.exit(0);
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
    }

    private static void run() throws Exception {
        EventLoopGroup genericGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        try {
            check(genericGroup instanceof IoEventLoopGroup, "Expected a Netty 4.2 IoEventLoopGroup");
            SdkEventLoopGroup sdkGroup = SdkEventLoopGroup.create(genericGroup);
            assertRegistersChannels(sdkGroup, NioSocketChannel.class, NioDatagramChannel.class);
            assertRequestSucceeds(sdkGroup);
            check(!genericGroup.isShuttingDown(), "The client must not shut down a caller-owned event loop group");
        } finally {
            shutdown(genericGroup);
        }

        EventLoopGroup localGroup = new MultiThreadIoEventLoopGroup(1, LocalIoHandler.newFactory());
        try {
            assertUnknownEventLoopGroupRejected(localGroup);
        } finally {
            shutdown(localGroup);
        }
    }
}
