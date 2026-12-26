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
import static org.assertj.core.api.Assertions.catchThrowable;
import static software.amazon.awssdk.http.nio.netty.NettyNioAsyncHttpClientTestUtils.createProvider;
import static software.amazon.awssdk.http.nio.netty.NettyNioAsyncHttpClientTestUtils.createRequest;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.http.Protocol;
import software.amazon.awssdk.http.async.AsyncExecuteRequest;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;

class NettyNioAsyncHttpClientConnectionResetTest {

    private static final int SERVER_TIMEOUT_MILLIS = 10_000;
    private static final int HTTP2_CLIENT_PREFACE_LENGTH = 24;
    private static final byte[] EMPTY_SETTINGS_FRAME = {0, 0, 0, 0x4, 0, 0, 0, 0, 0};
    private static final int HTTP2_DATA_FRAME_TYPE = 0x0;
    private static final int HTTP2_HEADERS_FRAME_TYPE = 0x1;
    private static final int HTTP2_END_STREAM_FLAG = 0x1;

    private ServerSocket serverSocket;
    private ExecutorService serverExecutor;
    private CompletableFuture<Void> serverResult;

    @BeforeEach
    void setUp() throws IOException {
        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        serverSocket.setSoTimeout(SERVER_TIMEOUT_MILLIS);
        serverExecutor = Executors.newSingleThreadExecutor();
    }

    @AfterEach
    void tearDown() throws Exception {
        try {
            serverSocket.close();
        } finally {
            serverExecutor.shutdownNow();
            assertThat(serverExecutor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void execute_whenServerResetsConnection_failsWithClosedConnectionIOException() throws Exception {
        serverResult = CompletableFuture.runAsync(this::readRequestThenReset, serverExecutor);
        Throwable[] failures = executeRequest(NettyNioAsyncHttpClient.builder());

        for (Throwable failure : failures) {
            assertClosedConnectionFromReset(failure);
            assertThat(failure.getCause().getCause()).hasMessageContaining("Connection reset");
        }
    }

    @Test
    void execute_whenServerResetsHttp2Connection_failsWithClosedConnectionIOException() throws Exception {
        serverResult = CompletableFuture.runAsync(this::readHttp2RequestThenReset, serverExecutor);
        Throwable[] failures = executeRequest(NettyNioAsyncHttpClient.builder().protocol(Protocol.HTTP2));

        for (Throwable failure : failures) {
            assertClosedConnectionFromReset(failure);
            assertThat(failure.getCause().getCause()).hasMessageContaining("An error occurred on the connection");
            assertThat(failure.getCause().getCause().getCause())
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Connection reset");
        }
    }

    @Test
    void execute_whenServerClosesConnectionBeforeLastChunk_failsWithClosedConnectionIOException() throws Exception {
        String truncatedResponse = "Transfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n";
        serverResult = CompletableFuture.runAsync(() -> respondThenClose(truncatedResponse), serverExecutor);
        Throwable[] failures = executeRequest(NettyNioAsyncHttpClient.builder());

        for (Throwable failure : failures) {
            assertThat(failure).isInstanceOf(ExecutionException.class);
            assertThat(failure.getCause())
                .isInstanceOf(IOException.class)
                .hasMessageContaining("The connection was closed during the request");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Transfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\n",
        // Without a length or chunks, closing the connection is what ends the body.
        "\r\nhello"
    })
    void execute_whenServerClosesConnectionAfterCompleteBody_succeeds(String completeResponse) throws Exception {
        serverResult = CompletableFuture.runAsync(() -> respondThenClose(completeResponse), serverExecutor);

        assertThat(executeRequest(NettyNioAsyncHttpClient.builder())).containsOnlyNulls();
    }

    private Throwable[] executeRequest(NettyNioAsyncHttpClient.Builder clientBuilder) throws Exception {
        Throwable executeFailure;
        Throwable handlerFailure;
        try (SdkAsyncHttpClient client = clientBuilder.build()) {
            RecordingResponseHandler recorder = new RecordingResponseHandler();
            URI uri = new URI("http", null, serverSocket.getInetAddress().getHostAddress(), serverSocket.getLocalPort(),
                              null, null, null);
            CompletableFuture<Void> executeFuture = client.execute(AsyncExecuteRequest.builder()
                                                                                      .request(createRequest(uri))
                                                                                      .requestContentPublisher(createProvider(""))
                                                                                      .responseHandler(recorder)
                                                                                      .build());
            executeFailure = catchThrowable(() -> executeFuture.get(10, TimeUnit.SECONDS));
            handlerFailure = catchThrowable(() -> recorder.completeFuture.get(10, TimeUnit.SECONDS));
        }
        serverResult.get(10, TimeUnit.SECONDS);
        return new Throwable[] {executeFailure, handlerFailure};
    }

    private static void assertClosedConnectionFromReset(Throwable thrown) {
        assertThat(thrown).isInstanceOf(ExecutionException.class);
        assertThat(thrown.getCause())
            .isInstanceOf(IOException.class)
            .hasMessageContaining("The connection was closed during the request");
        assertThat(thrown.getCause().getCause()).isInstanceOf(IOException.class);
    }

    private void readRequestThenReset() {
        try (Socket socket = serverSocket.accept()) {
            socket.setSoTimeout(SERVER_TIMEOUT_MILLIS);
            readUntilEndOfHeaders(socket.getInputStream());
            // A zero linger timeout makes close() send a TCP RST instead of a FIN.
            socket.setSoLinger(true, 0);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private void respondThenClose(String headersAndBody) {
        try (Socket socket = serverSocket.accept()) {
            socket.setSoTimeout(SERVER_TIMEOUT_MILLIS);
            readUntilEndOfHeaders(socket.getInputStream());
            socket.getOutputStream().write(("HTTP/1.1 200 OK\r\n" + headersAndBody).getBytes(StandardCharsets.US_ASCII));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private void readHttp2RequestThenReset() {
        try (Socket socket = serverSocket.accept()) {
            socket.setSoTimeout(SERVER_TIMEOUT_MILLIS);
            DataInputStream in = new DataInputStream(socket.getInputStream());
            in.readFully(new byte[HTTP2_CLIENT_PREFACE_LENGTH]);
            OutputStream out = socket.getOutputStream();
            out.write(EMPTY_SETTINGS_FRAME);
            out.flush();
            readFramesUntilRequestStreamEnds(in);
            socket.setSoLinger(true, 0);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static void readFramesUntilRequestStreamEnds(DataInputStream in) throws IOException {
        while (true) {
            byte[] header = new byte[9];
            in.readFully(header);
            int length = ((header[0] & 0xFF) << 16) | ((header[1] & 0xFF) << 8) | (header[2] & 0xFF);
            int type = header[3];
            int flags = header[4];
            int streamId = ((header[5] & 0x7F) << 24) | ((header[6] & 0xFF) << 16) | ((header[7] & 0xFF) << 8)
                           | (header[8] & 0xFF);
            in.readFully(new byte[length]);
            boolean headersOrData = type == HTTP2_DATA_FRAME_TYPE || type == HTTP2_HEADERS_FRAME_TYPE;
            if (streamId != 0 && headersOrData && (flags & HTTP2_END_STREAM_FLAG) != 0) {
                return;
            }
        }
    }

    private static void readUntilEndOfHeaders(InputStream in) throws IOException {
        StringBuilder received = new StringBuilder();
        int b;
        while ((b = in.read()) != -1) {
            received.append((char) b);
            if (received.indexOf("\r\n\r\n") >= 0) {
                return;
            }
        }
        throw new IOException("Connection closed before the request headers were read: " + received);
    }
}
