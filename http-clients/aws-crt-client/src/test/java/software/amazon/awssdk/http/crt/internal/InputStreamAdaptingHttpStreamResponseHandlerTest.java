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

package software.amazon.awssdk.http.crt.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import software.amazon.awssdk.crt.http.HttpHeader;
import software.amazon.awssdk.crt.http.HttpHeaderBlock;
import software.amazon.awssdk.crt.http.HttpStreamBaseResponseHandler;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.http.crt.internal.response.InputStreamAdaptingHttpStreamResponseHandler;
import software.amazon.awssdk.utils.async.SimplePublisher;

public class InputStreamAdaptingHttpStreamResponseHandlerTest extends BaseHttpStreamResponseHandlerTest {

    @Override
    HttpStreamBaseResponseHandler responseHandler() {
        return new InputStreamAdaptingHttpStreamResponseHandler(requestFuture, () -> { });
    }

    @Override
    HttpStreamBaseResponseHandler responseHandlerWithMockedPublisher(SimplePublisher<ByteBuffer> simplePublisher) {
        return new InputStreamAdaptingHttpStreamResponseHandler(requestFuture, simplePublisher, () -> { });
    }

    @Test
    void onResponseHeadersDone_whenMainHeadersArrive_invokesCallbackBeforeCompletingRequest() {
        Instant expectedResponseTime = Instant.parse("2026-01-02T03:04:05Z");
        AtomicReference<Instant> responseHeadersReceivedTime = new AtomicReference<>();
        InputStreamAdaptingHttpStreamResponseHandler handler =
            new InputStreamAdaptingHttpStreamResponseHandler(
                requestFuture,
                () -> responseHeadersReceivedTime.set(expectedResponseTime));

        handler.onResponseHeadersDone(httpStream, HttpHeaderBlock.MAIN.getValue());

        assertThat(responseHeadersReceivedTime).hasValue(expectedResponseTime);
        assertThat(requestFuture).isNotDone();

        handler.onResponseBody(httpStream, new byte[] { 1 });

        assertThat(requestFuture).isDone();
    }

    @Test
    void onResponseHeadersDone_whenHeadersAreNotMain_doesNotInvokeCallback() {
        Runnable responseHeadersReceivedCallback = Mockito.mock(Runnable.class);
        InputStreamAdaptingHttpStreamResponseHandler handler =
            new InputStreamAdaptingHttpStreamResponseHandler(requestFuture, responseHeadersReceivedCallback);

        handler.onResponseHeadersDone(httpStream, HttpHeaderBlock.INFORMATIONAL.getValue());
        handler.onResponseHeadersDone(httpStream, HttpHeaderBlock.TRAILING.getValue());

        verify(responseHeadersReceivedCallback, never()).run();
        assertThat(requestFuture).isNotDone();
    }

    @Test
    void abortStream_shouldCancelAndCloseStream() throws IOException {
        HttpHeader[] httpHeaders = getHttpHeaders();

        responseHandler.onResponseHeaders(httpStream, 500, HttpHeaderBlock.MAIN.getValue(),
                                          httpHeaders);
        responseHandler.onResponseHeadersDone(httpStream, 0);
        responseHandler.onResponseBody(httpStream,
                                       RandomStringUtils.random(1 * 1024 * 1024).getBytes(StandardCharsets.UTF_8));

        SdkHttpFullResponse response = ((CompletableFuture<SdkHttpFullResponse>) requestFuture).join();
        assertThat(response.content()).isPresent();
        AbortableInputStream abortableInputStream = response.content().get();

        abortableInputStream.read();
        abortableInputStream.abort();

        InOrder inOrder = Mockito.inOrder(httpStream);
        inOrder.verify(httpStream).cancel();
        inOrder.verify(httpStream).close();
    }

    @Test
    void closeStream_shouldCloseStreamWithoutCancel() throws IOException {
        HttpHeader[] httpHeaders = getHttpHeaders();

        responseHandler.onResponseHeaders(httpStream, 500, HttpHeaderBlock.MAIN.getValue(),
                                          httpHeaders);
        responseHandler.onResponseHeadersDone(httpStream, 0);
        responseHandler.onResponseBody(httpStream,
                                       RandomStringUtils.random(1 * 1024 * 1024).getBytes(StandardCharsets.UTF_8));

        SdkHttpFullResponse response = ((CompletableFuture<SdkHttpFullResponse>) requestFuture).join();
        assertThat(response.content()).isPresent();
        AbortableInputStream abortableInputStream = response.content().get();

        abortableInputStream.read();
        abortableInputStream.close();

        verify(httpStream).close();
    }

    @Test
    void cancelFuture_shouldCancelAndCloseStream() {
        HttpHeader[] httpHeaders = getHttpHeaders();

        responseHandler.onResponseHeaders(httpStream, 200, HttpHeaderBlock.MAIN.getValue(),
                                          httpHeaders);

        requestFuture.completeExceptionally(new RuntimeException());

        InOrder inOrder = Mockito.inOrder(httpStream);
        inOrder.verify(httpStream).cancel();
        inOrder.verify(httpStream).close();
    }
}
