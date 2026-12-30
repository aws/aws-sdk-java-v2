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

import io.netty.channel.DefaultEventLoopGroup;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import software.amazon.awssdk.http.nio.netty.SdkEventLoopGroup;

/**
 * Runs Netty 4.1 native-image checks.
 */
public final class Netty41NativeImageMain {

    private Netty41NativeImageMain() {
    }

    public static void main(String[] args) {
        try {
            run();
            System.out.println("Netty 4.1 native image checks passed");
            System.exit(0);
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
    }

    private static void run() throws Exception {
        check(!isClassPresent(), "io.netty.channel.IoEventLoopGroup must be absent on Netty 4.1");

        EventLoopGroup unknownGroup = new DefaultEventLoopGroup(1);
        try {
            assertUnknownEventLoopGroupRejected(unknownGroup);
        } finally {
            shutdown(unknownGroup);
        }

        EventLoopGroup nioGroup = new NioEventLoopGroup(1);
        try {
            SdkEventLoopGroup sdkGroup = SdkEventLoopGroup.create(nioGroup);
            assertRegistersChannels(sdkGroup, NioSocketChannel.class, NioDatagramChannel.class);
            assertRequestSucceeds(sdkGroup);
            check(!nioGroup.isShuttingDown(), "The client must not shut down a caller-owned event loop group");
        } finally {
            shutdown(nioGroup);
        }
    }

    private static boolean isClassPresent() {
        try {
            Class.forName("io.netty.channel.IoEventLoopGroup");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }
}
