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

package software.amazon.awssdk.s3.mockserver.server.wiremock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import software.amazon.awssdk.s3.mockserver.helpers.CaseInsensitiveMap;
import software.amazon.awssdk.s3.mockserver.helpers.CaseInsensitiveTreeMap;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.CapturedResponse;
import software.amazon.awssdk.s3.mockserver.server.ChunkedCapturingInputStream;
import software.amazon.awssdk.s3.mockserver.server.ExchangeState;

final class MockExchange {

    private static final Logger LOG = LogManager.getLogger("software.amazon.awssdk.s3.mockserver.server.wiremock");

    private final String method;
    private final String target;
    private final List<String[]> headers;
    private final long startNanos;
    private final long epoch;
    private final int captureCap;
    private final Runnable onChange;
    private final Consumer<MockExchange> onSettled;

    private ExchangeState state = ExchangeState.REQUEST_STREAMING;
    private long endNanos;

    private final boolean requestHasBody;
    private final ByteArrayOutputStream requestPrefix = new ByteArrayOutputStream();
    private long requestLength;
    private final MessageDigest requestDigest;
    private final ChunkedCapturingInputStream decoder;
    private final boolean httpChunkedPlain;
    private final Feed feed;
    private String decodeFault;
    private byte[] finishedRequestDigest;
    private boolean requestEnded;

    private int status;
    private String statusText;
    private CaseInsensitiveMap<List<String>> responseHeaders;
    private final ByteArrayOutputStream responsePrefix = new ByteArrayOutputStream();
    private long responseLength;
    private boolean responseFailed;
    private boolean responseBodyOpened;
    private boolean bodyDecodedByTransformer;

    MockExchange(String method, String target, List<String[]> headers, long startNanos, long epoch, int captureCap,
                 Runnable onChange, Consumer<MockExchange> onSettled) {
        this.method = method;
        this.target = target;
        this.headers = Collections.unmodifiableList(new ArrayList<>(headers));
        this.startNanos = startNanos;
        this.epoch = epoch;
        this.captureCap = captureCap;
        this.onChange = onChange;
        this.onSettled = onSettled;
        this.requestHasBody = header("Content-Length") != null || headerContains("Transfer-Encoding", "chunked");
        this.requestDigest = requestHasBody ? newSha256() : null;
        boolean awsChunked = ChunkedCapturingInputStream.isAwsChunked(header("Content-Encoding"),
                header("x-amz-content-sha256"));
        boolean httpChunked = headerContains("Transfer-Encoding", "chunked");
        if (awsChunked) {
            this.feed = new Feed();
            this.decoder = new ChunkedCapturingInputStream(feed, captureCap);
        } else {
            this.feed = null;
            this.decoder = null;
        }
        this.httpChunkedPlain = httpChunked && !awsChunked;
    }

    long epoch() {
        return epoch;
    }

    String method() {
        return method;
    }

    String describe() {
        return method + " " + target;
    }

    synchronized ExchangeState state() {
        return state;
    }

    synchronized boolean settled() {
        return state.terminal();
    }

    synchronized boolean hasResponseHead() {
        return responseHeaders != null;
    }

    synchronized long requestBodyLength() {
        return requestLength;
    }

    synchronized String decodeFault() {
        return decodeFault;
    }

    void requestContent(ByteBuffer bytes) {
        synchronized (this) {
            byte[] chunk = new byte[bytes.remaining()];
            bytes.get(chunk);
            requestLength += chunk.length;
            int room = captureCap - requestPrefix.size();
            if (room > 0) {
                requestPrefix.write(chunk, 0, Math.min(room, chunk.length));
            }
            if (requestDigest != null && decoder == null) {
                requestDigest.update(chunk);
            }
            if (decoder != null && decodeFault == null) {
                feed.set(chunk);
                try {
                    byte[] sink = new byte[16384];
                    while (decoder.read(sink, 0, sink.length) >= 0) {
                        continue;
                    }
                } catch (IOException e) {
                    decodeFault = e.getMessage();
                }
            }
        }
        onChange.run();
    }

    void requestEnded() {
        synchronized (this) {
            if (requestEnded) {
                return;
            }
            requestEnded = true;
            if (requestDigest != null) {
                finishedRequestDigest = decoder != null ? decoder.fullBodyDigest() : requestDigest.digest();
            }
            if (state != ExchangeState.REQUEST_STREAMING) {
                return;
            }
        }
        advanceTo(ExchangeState.AWAITING_RESPONSE);
    }

    void requestAborted() {
        synchronized (this) {
            if (requestEnded || state != ExchangeState.REQUEST_STREAMING) {
                return;
            }
        }
        advanceTo(ExchangeState.REQUEST_ABORTED);
    }

    void responseHead(int statusCode, String reason, CaseInsensitiveMap<List<String>> renderedHeaders) {
        synchronized (this) {
            this.status = statusCode;
            this.statusText = reason;
            this.responseHeaders = renderedHeaders;
        }
        advanceTo(ExchangeState.RESPONSE_STREAMING);
    }

    void responseContent(byte[] b, int off, int len) {
        synchronized (this) {
            responseLength += len;
            int room = captureCap - responsePrefix.size();
            if (room > 0) {
                responsePrefix.write(b, off, Math.min(room, len));
            }
        }
    }

    void responseComplete() {
        advanceTo(ExchangeState.COMPLETE);
    }

    void responseEndedShort(long sent, long declared) {
        fail("the response body ended after " + sent + " of its declared " + declared + " bytes");
    }

    void responseTruncated() {
        advanceTo(ExchangeState.RESPONSE_TRUNCATED);
    }

    synchronized void bodyDecodedByTransformer() {
        bodyDecodedByTransformer = true;
    }

    synchronized boolean decodedByTransformer() {
        return bodyDecodedByTransformer;
    }

    synchronized void responseBodyOpened() {
        responseBodyOpened = true;
    }

    void responseFailed() {
        boolean writingBody;
        synchronized (this) {
            responseFailed = true;
            writingBody = responseBodyOpened;
        }
        if (!writingBody) {
            fail("Jetty failed the response before its body");
        }
    }

    synchronized boolean responseFailureReported() {
        return responseFailed;
    }

    void fail(String why) {
        ExchangeState before;
        synchronized (this) {
            before = state;
        }
        if (!before.terminal()) {
            LOG.debug("{} failed in {}: {}", describe(), before, why);
        }
        advanceTo(ExchangeState.FAILED);
    }

    private void advanceTo(ExchangeState next) {
        boolean settledNow;
        synchronized (this) {
            ExchangeState current = state;
            if (current.terminal()) {
                if (next != ExchangeState.FAILED) {
                    throw new IllegalStateException(
                            "cannot move a settled exchange " + describe() + " from " + current + " to " + next);
                }
                return;
            }
            if (rank(next) < rank(current)) {
                throw new IllegalStateException(
                        "cannot move exchange " + describe() + " backwards from " + current + " to " + next);
            }
            if (next.terminal()) {
                endNanos = System.nanoTime();
            }
            state = next;
            settledNow = next.terminal();
        }
        onChange.run();
        if (settledNow) {
            onSettled.accept(this);
        }
    }

    private static int rank(ExchangeState s) {
        switch (s) {
            case REQUEST_STREAMING:
                return 0;
            case AWAITING_RESPONSE:
                return 1;
            case RESPONSE_STREAMING:
                return 2;
            default:
                return 3;
        }
    }

    synchronized CapturedExchange snapshot() {
        long end = state.terminal() ? endNanos : System.nanoTime();
        CapturedResponse response = responseHeaders == null ? null
                : new CapturedResponse(status, statusText, responseHeaders, responsePrefix.toByteArray(), null,
                        responseLength);
        return new CapturedExchange(capturedRequest(), response, null, null, startNanos, end, state);
    }

    private CapturedRequest capturedRequest() {
        int q = target.indexOf('?');
        String path = q < 0 ? target : target.substring(0, q);
        String query = q < 0 ? "" : target.substring(q + 1);
        Map<String, List<String>> queryParameters = new LinkedHashMap<>();
        if (!query.isEmpty()) {
            for (String pair : query.split("&")) {
                if (pair.isEmpty()) {
                    continue;
                }
                int eq = pair.indexOf('=');
                String name = eq < 0 ? pair : pair.substring(0, eq);
                String value = eq < 0 ? "" : pair.substring(eq + 1);
                queryParameters.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
            }
        }
        CaseInsensitiveTreeMap<List<String>> headerMap = new CaseInsensitiveTreeMap<>();
        for (String[] h : headers) {
            headerMap.computeIfAbsent(h[0], k -> new ArrayList<>()).add(h[1]);
        }
        byte[] raw = requestPrefix.toByteArray();
        byte[] decoded = decoder != null ? decoder.decodedBody() : httpChunkedPlain ? raw : null;
        long payloadLength = decoder != null ? decoder.fullBodyLength() : requestLength;
        CaseInsensitiveTreeMap<List<String>> trailers = new CaseInsensitiveTreeMap<>();
        if (decoder != null && requestEnded) {
            trailers.putAll(decoder.trailers());
        }
        return new CapturedRequest(method, path, queryParameters, headerMap, raw, decoded, payloadLength,
                finishedRequestDigest, trailers, connectHost());
    }

    private String connectHost() {
        String host = header("Host");
        if (host == null) {
            return null;
        }
        int colon = host.lastIndexOf(':');
        return colon > 0 && host.indexOf(']') < colon ? host.substring(0, colon) : host;
    }

    private String header(String name) {
        for (String[] h : headers) {
            if (h[0].equalsIgnoreCase(name)) {
                return h[1];
            }
        }
        return null;
    }

    private boolean headerContains(String name, String token) {
        String value = header(name);
        return value != null && value.toLowerCase(Locale.ROOT).contains(token);
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static final class Feed extends InputStream {
        private byte[] chunk = new byte[0];
        private int pos;

        void set(byte[] next) {
            chunk = next;
            pos = 0;
        }

        @Override
        public int read() {
            return pos < chunk.length ? chunk[pos++] & 0xFF : -1;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (pos >= chunk.length) {
                return -1;
            }
            int n = Math.min(len, chunk.length - pos);
            System.arraycopy(chunk, pos, b, off, n);
            pos += n;
            return n;
        }
    }
}
