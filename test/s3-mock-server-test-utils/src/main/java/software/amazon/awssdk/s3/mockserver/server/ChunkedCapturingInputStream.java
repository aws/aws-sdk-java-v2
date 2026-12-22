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

package software.amazon.awssdk.s3.mockserver.server;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

public final class ChunkedCapturingInputStream extends InputStream {

    static final int MAX_LINE_CHARS = 8192;

    static final int MAX_TRAILERS = 64;

    private enum State { SIZE, DATA, AFTER_DATA, TRAILER, DONE }

    private final InputStream in;
    private final int captureCap;
    private State state = State.SIZE;
    private final StringBuilder line = new StringBuilder();
    private long dataRemaining;
    private int crlfRemaining;
    private final ByteArrayOutputStream decoded = new ByteArrayOutputStream();
    private final MessageDigest fullBodyDigest = newSha256();
    private byte[] finishedDigest;
    private final AtomicLong fullBodyLength = new AtomicLong();
    private final Map<String, List<String>> trailers = new LinkedHashMap<>();
    private int trailerCount;

    public ChunkedCapturingInputStream(InputStream in, int captureCap) {
        this.in = in;
        this.captureCap = captureCap;
    }

    public static boolean isAwsChunked(String contentEncoding, String contentSha256) {
        return (contentEncoding != null && contentEncoding.toLowerCase(java.util.Locale.ROOT).contains("aws-chunked"))
                || (contentSha256 != null && contentSha256.trim().startsWith("STREAMING-"));
    }

    public byte[] decodedBody() {
        return decoded.toByteArray();
    }

    public byte[] fullBodyDigest() {
        if (finishedDigest == null) {
            finishedDigest = fullBodyDigest.digest();
        }
        return finishedDigest.clone();
    }

    public long fullBodyLength() {
        return fullBodyLength.get();
    }

    public Map<String, List<String>> trailers() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(trailers));
    }

    @Override
    public int read() throws IOException {
        int c = in.read();
        if (c >= 0) {
            feed(c);
        }
        return c;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        int n = in.read(b, off, len);
        int i = 0;
        while (i < n && state != State.DONE) {
            if (state == State.DATA) {
                int run = (int) Math.min(dataRemaining, n - i);
                data(b, off + i, run);
                i += run;
            } else {
                feed(b[off + i] & 0xFF);
                i++;
            }
        }
        return n;
    }

    private void data(byte[] b, int off, int len) {
        int room = captureCap - decoded.size();
        if (room > 0) {
            decoded.write(b, off, Math.min(len, room));
        }
        fullBodyDigest.update(b, off, len);
        fullBodyLength.addAndGet(len);
        dataRemaining -= len;
        if (dataRemaining == 0) {
            state = State.AFTER_DATA;
            crlfRemaining = 2;
        }
    }

    private void feed(int c) throws IOException {
        switch (state) {
            case SIZE:
                if (c == '\n') {
                    long size = parseSize(line.toString());
                    line.setLength(0);
                    if (size == 0) {
                        state = State.TRAILER;
                    } else {
                        dataRemaining = size;
                        state = State.DATA;
                    }
                } else if (c != '\r') {
                    append(c);
                }
                break;
            case DATA:
                data(new byte[]{(byte) c}, 0, 1);
                break;
            case AFTER_DATA:
                if (--crlfRemaining == 0) {
                    state = State.SIZE;
                }
                break;
            case TRAILER:
                if (c == '\n') {
                    String header = line.toString();
                    line.setLength(0);
                    if (header.isEmpty()) {
                        state = State.DONE;
                    } else {
                        addTrailer(header);
                    }
                } else if (c != '\r') {
                    append(c);
                }
                break;
            default:
                break;
        }
    }

    private void append(int c) throws IOException {
        if (line.length() >= MAX_LINE_CHARS) {
            throw new IOException("a chunked " + (state == State.SIZE ? "size" : "trailer") + " line ran past "
                    + MAX_LINE_CHARS + " characters without a newline");
        }
        line.append((char) c);
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static long parseSize(String sizeLine) throws IOException {
        int semi = sizeLine.indexOf(';');
        String hex = (semi >= 0 ? sizeLine.substring(0, semi) : sizeLine).trim();
        if (hex.isEmpty() || hex.length() > 16) {
            throw malformedSize(sizeLine);
        }
        long size = 0;
        for (int i = 0; i < hex.length(); i++) {
            int digit = Character.digit(hex.charAt(i), 16);
            if (digit < 0) {
                throw malformedSize(sizeLine);
            }
            size = (size << 4) | digit;
        }
        if (size < 0) {
            throw malformedSize(sizeLine);
        }
        return size;
    }

    private static IOException malformedSize(String sizeLine) {
        String shown = sizeLine.length() <= 64 ? sizeLine : sizeLine.substring(0, 64) + "...";
        return new IOException("malformed chunk size line \"" + shown + "\"");
    }

    private void addTrailer(String header) throws IOException {
        if (trailerCount == MAX_TRAILERS) {
            throw new IOException("a chunked body carried more than " + MAX_TRAILERS + " trailer lines");
        }
        trailerCount++;
        int colon = header.indexOf(':');
        if (colon <= 0) {
            return;
        }
        String name = header.substring(0, colon).trim().toLowerCase();
        String value = header.substring(colon + 1).trim();
        trailers.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
    }
}
