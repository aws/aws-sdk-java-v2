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

import static org.assertj.core.api.Assertions.assertThat;

import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.SslHandler;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * Tests that the SDK enables HTTPS hostname verification on its SSL engines even when the Netty 4.2 SSL context
 * disables it.
 */
public class Netty42SslEngineConfigurationTest {

    @Test
    void newSslHandler_whenNettyEndpointIdentificationDisabled_enablesHttpsEndpointIdentification() throws Exception {
        // Netty 4.2 enables hostname verification by default, so disable it to prove the SDK sets it itself.
        SslContext sslContext = SslContextBuilder.forClient().endpointIdentificationAlgorithm(null).build();
        assertThat(sslContext.newEngine(UnpooledByteBufAllocator.DEFAULT, "localhost", 443)
                             .getSSLParameters()
                             .getEndpointIdentificationAlgorithm())
            .isNull();

        SslHandler sslHandler = NettyUtils.newSslHandler(sslContext, UnpooledByteBufAllocator.DEFAULT, "localhost", 443,
                                                         Duration.ofSeconds(1));

        assertThat(sslHandler.engine().getSSLParameters().getEndpointIdentificationAlgorithm()).isEqualTo("HTTPS");
    }
}
