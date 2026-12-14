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

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.handler.codec.http.HttpClientCodec;
import io.netty.handler.codec.http2.Http2FrameCodec;
import io.netty.handler.ssl.SslHandler;
import io.netty.resolver.AddressResolverGroup;
import io.netty.util.Version;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.SdkTestInternalApi;
import software.amazon.awssdk.http.nio.netty.internal.utils.NettyClientLogger;
import software.amazon.awssdk.utils.LogSanitizer;

/**
 * Logs one warning when the classpath mixes Netty 4.1 and Netty 4.2 modules.
 */
@SdkInternalApi
public final class NettyVersionChecker {
    private static final NettyClientLogger log = NettyClientLogger.getLogger(NettyVersionChecker.class);
    private static final NettyVersionChecker INSTANCE = new NettyVersionChecker(NettyVersionChecker::moduleVersions);

    private final Supplier<Map<String, String>> moduleVersions;
    private final AtomicBoolean checked = new AtomicBoolean();

    @SdkTestInternalApi
    NettyVersionChecker(Supplier<Map<String, String>> moduleVersions) {
        this.moduleVersions = moduleVersions;
    }

    /**
     * Logs a warning the first time it is called if the loaded Netty modules come from both Netty 4.1 and Netty 4.2.
     */
    public static void warnOnceIfMixedVersions() {
        INSTANCE.check();
    }

    @SdkTestInternalApi
    void check() {
        if (!checked.compareAndSet(false, true)) {
            return;
        }
        try {
            Map<String, String> versions = moduleVersions.get();
            if (hasNettyLine(versions, "4.1.") && hasNettyLine(versions, "4.2.")) {
                log.warn(null, () -> mixedVersionsMessage(versions));
            }
        } catch (RuntimeException | LinkageError e) {
            log.debug(null, () -> "Unable to check the Netty module versions.", e);
        }
    }

    private static boolean hasNettyLine(Map<String, String> versions, String linePrefix) {
        return versions.values().stream().anyMatch(v -> v != null && v.startsWith(linePrefix));
    }

    private static String mixedVersionsMessage(Map<String, String> versions) {
        StringBuilder modules = new StringBuilder();
        versions.forEach((module, version) -> {
            if (version != null) {
                if (modules.length() > 0) {
                    modules.append(", ");
                }
                modules.append(module).append(' ').append(version);
            }
        });
        return LogSanitizer.escapeControlCharacters(
            "The classpath mixes Netty 4.1 and Netty 4.2 modules, which can cause NettyNioAsyncHttpClient requests to "
            + "fail: " + modules + ". To fix this, remove per-module Netty version overrides and import "
            + "io.netty:netty-bom at the Netty version used by this AWS SDK release, or use an earlier AWS SDK for Java "
            + "version that depends on Netty 4.1.");
    }

    // Each class belongs to a package that stays in the same Netty module on 4.1 and 4.2.
    private static Map<String, String> moduleVersions() {
        Map<String, String> versions = new LinkedHashMap<>();
        versions.put("netty-common", implementationVersion(Version.class));
        versions.put("netty-buffer", implementationVersion(ByteBuf.class));
        versions.put("netty-transport", implementationVersion(Channel.class));
        versions.put("netty-resolver", implementationVersion(AddressResolverGroup.class));
        versions.put("netty-handler", implementationVersion(SslHandler.class));
        versions.put("netty-codec-http", implementationVersion(HttpClientCodec.class));
        versions.put("netty-codec-http2", implementationVersion(Http2FrameCodec.class));
        return versions;
    }

    private static String implementationVersion(Class<?> clazz) {
        Package pkg = clazz.getPackage();
        return pkg == null ? null : pkg.getImplementationVersion();
    }
}
