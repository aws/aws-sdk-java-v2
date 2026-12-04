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

import io.netty.util.Version;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests that selected Netty artifacts resolve to 4.2 and that the classpath exposes an API absent from Netty 4.1.
 */
public class NettyVersionTest {

    @ParameterizedTest
    @ValueSource(strings = {"netty-common", "netty-buffer", "netty-transport", "netty-handler", "netty-codec-http",
                            "netty-codec-http2", "netty-resolver"})
    void classpath_whenModuleBuilt_resolvesNetty42Artifact(String artifactId) {
        Map<String, Version> versions = Version.identify();

        assertThat(versions).containsKey(artifactId);
        assertThat(versions.get(artifactId).artifactVersion()).startsWith("4.2.");
    }

    @Test
    void classpath_whenModuleBuilt_containsNetty42OnlyEventLoopApi() throws ClassNotFoundException {
        assertThat(Class.forName("io.netty.channel.IoEventLoopGroup")).isInterface();
    }
}
