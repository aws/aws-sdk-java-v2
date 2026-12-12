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

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static software.amazon.awssdk.core.internal.util.AsyncResponseHandlerTestUtils.noOpResponseHandler;
import static utils.HttpTestUtils.executionContext;
import static utils.HttpTestUtils.testAsyncClientBuilder;

import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.exception.ApiCallAttemptTimeoutException;
import software.amazon.awssdk.core.http.NoopTestRequest;
import software.amazon.awssdk.core.internal.http.AmazonAsyncHttpClient;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import utils.ValidSdkObjects;

/**
 * Tests that the API call attempt timeout fails a request while the client's only event loop is blocked.
 */
public class NettyNioAsyncHttpClientBlockedEventLoopTest {

    private ServerSocket server;
    private SdkEventLoopGroup eventLoopGroup;
    private SdkAsyncHttpClient nettyClient;
    private AmazonAsyncHttpClient httpClient;
    private CountDownLatch unblockEventLoop;

    @BeforeEach
    public void setUp() throws Exception {
        server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        eventLoopGroup = SdkEventLoopGroup.builder().numberOfThreads(1).build();
        nettyClient = NettyNioAsyncHttpClient.builder()
                                             .eventLoopGroup(eventLoopGroup)
                                             .connectionAcquisitionTimeout(Duration.ofSeconds(10))
                                             .build();
        httpClient = testAsyncClientBuilder().asyncHttpClient(nettyClient)
                                             .apiCallAttemptTimeout(Duration.ofMillis(500))
                                             .build();
        unblockEventLoop = new CountDownLatch(1);
    }

    @AfterEach
    public void tearDown() throws Exception {
        unblockEventLoop.countDown();
        httpClient.close();
        nettyClient.close();
        eventLoopGroup.eventLoopGroup().shutdownGracefully(0, 5, SECONDS).awaitUninterruptibly();
        server.close();
    }

    @Test
    public void execute_whenEventLoopBlocked_failsWithApiCallAttemptTimeoutBeforeAcquireTimeout() throws Exception {
        CountDownLatch eventLoopBlocked = new CountDownLatch(1);
        eventLoopGroup.eventLoopGroup().execute(() -> {
            eventLoopBlocked.countDown();
            try {
                unblockEventLoop.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertThat(eventLoopBlocked.await(5, SECONDS)).isTrue();

        CompletableFuture<?> response = httpClient.requestExecutionBuilder()
                                                  .request(request())
                                                  .originalRequest(NoopTestRequest.builder().build())
                                                  .executionContext(executionContext(null))
                                                  .execute(noOpResponseHandler());

        assertThatThrownBy(() -> response.get(5, SECONDS))
            .isInstanceOf(ExecutionException.class)
            .hasCauseInstanceOf(ApiCallAttemptTimeoutException.class);
    }

    private SdkHttpFullRequest request() {
        return ValidSdkObjects.sdkHttpFullRequest(server.getLocalPort())
                              .host("localhost")
                              .contentStreamProvider(() -> new ByteArrayInputStream("test".getBytes()))
                              .build();
    }
}
