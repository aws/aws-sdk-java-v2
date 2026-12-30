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

package software.amazon.awssdk.http.auth.aws.internal.signer.util;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestException;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReferenceArray;
import javax.crypto.Mac;
import javax.crypto.ShortBufferException;
import javax.crypto.spec.SecretKeySpec;
import software.amazon.awssdk.annotations.NotThreadSafe;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.SdkTestInternalApi;

/**
 * Reusable working memory for one SigV4 signing step: a text buffer, its encoded bytes, a SHA-256 digest, an
 * HMAC-SHA256 {@link Mac}, a payload read buffer, and the header list being canonicalized.
 *
 * <p>Instances come from a bounded pool of 32 instances, or of the processor count rounded up to a power of two on
 * hosts with more than 32.
 * {@link #acquire()} never blocks: when the pool is empty it creates a new instance, and {@link #release()} drops an
 * instance when the pool is full. An instance belongs to one caller between acquire and release and must not be retained
 * or shared after release.
 *
 * <p>Release overwrites the text and encoded bytes, which held the canonical request and string to sign (including any
 * session token), and shrinks buffers that one large request grew. It does not clear the payload read buffer, because
 * the payload remains in the request being signed. The {@link Mac} keeps the last signing key, as the per-thread
 * {@code Mac} in {@link SigningAlgorithm} does; {@link V4SigningKeyCache} holds the same keys.
 */
@SdkInternalApi
@NotThreadSafe
public final class SigningScratch {
    private static final int POOL_SIZE = poolSize(Runtime.getRuntime().availableProcessors());
    private static final int POOL_MASK = POOL_SIZE - 1;
    private static final AtomicReferenceArray<SigningScratch> POOL = new AtomicReferenceArray<>(POOL_SIZE);

    private static final int INITIAL_TEXT_CAPACITY = 1024;
    private static final int MAX_RETAINED_TEXT_CAPACITY = 16 * 1024;
    private static final int READ_BUFFER_SIZE = 4096;
    private static final int INITIAL_HEADER_CAPACITY = 16;
    private static final int MAX_RETAINED_HEADER_CAPACITY = 256;
    private static final int SHA256_LENGTH = 32;
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    private final StringBuilder text = new StringBuilder(INITIAL_TEXT_CAPACITY);
    private final byte[] readBuffer = new byte[READ_BUFFER_SIZE];
    private final byte[] sha256Output = new byte[SHA256_LENGTH];
    private final byte[] hmacOutput = new byte[SHA256_LENGTH];
    private final char[] hexOutput = new char[SHA256_LENGTH * 2];
    private char[] chars = new char[INITIAL_TEXT_CAPACITY];
    private final MessageDigest sha256;
    private final Mac hmacSha256;
    private byte[] encoded = new byte[INITIAL_TEXT_CAPACITY];
    private int encodedLength;
    private int encodedUsed;
    private int textUsed;

    private String[] headerNames = new String[INITIAL_HEADER_CAPACITY];
    private List<?>[] headerValues = new List<?>[INITIAL_HEADER_CAPACITY];
    private int headerCount;

    private SigningScratch() {
        try {
            this.sha256 = MessageDigest.getInstance("SHA-256");
            this.hmacSha256 = Mac.getInstance(SigningAlgorithm.HMAC_SHA256.getAlgorithmName());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Unable to create the SHA-256 digest or HmacSHA256 MAC needed for SigV4 "
                                            + "signing: " + e.getMessage(), e);
        }
    }

    /**
     * Returns an instance for the caller's exclusive use until {@link #release()}.
     */
    public static SigningScratch acquire() {
        int start = Thread.currentThread().hashCode();
        for (int i = 0; i < POOL_SIZE; i++) {
            int slot = (start + i) & POOL_MASK;
            SigningScratch candidate = POOL.get(slot);
            if (candidate != null && POOL.compareAndSet(slot, candidate, null)) {
                return candidate;
            }
        }
        return new SigningScratch();
    }

    /**
     * Clears this instance and returns it to the pool. The caller must not use it afterwards.
     */
    public void release() {
        clear();
        int start = Thread.currentThread().hashCode();
        for (int i = 0; i < POOL_SIZE; i++) {
            int slot = (start + i) & POOL_MASK;
            if (POOL.get(slot) == null && POOL.compareAndSet(slot, null, this)) {
                return;
            }
        }
    }

    /**
     * Returns the text buffer, emptied.
     */
    public StringBuilder text() {
        textUsed = Math.max(textUsed, text.length());
        text.setLength(0);
        return text;
    }

    /**
     * Returns the SHA-256 digest of the UTF-8 encoding of {@code value}. The returned array belongs to this instance and
     * is overwritten by the next call.
     */
    public byte[] sha256(CharSequence value) {
        encode(value);
        sha256.reset();
        sha256.update(encoded, 0, encodedLength);
        return finishSha256();
    }

    /**
     * Reads {@code stream} to its end and returns the SHA-256 digest of its bytes. The returned array belongs to this
     * instance and is overwritten by the next call. The caller owns closing the stream.
     */
    public byte[] sha256(InputStream stream) throws IOException {
        sha256.reset();
        int read;
        while ((read = stream.read(readBuffer)) > -1) {
            sha256.update(readBuffer, 0, read);
        }
        return finishSha256();
    }

    /**
     * Returns the HMAC-SHA256 of the UTF-8 encoding of {@code value} under {@code key}. The returned array belongs to
     * this instance and is overwritten by the next call.
     */
    public byte[] hmacSha256(CharSequence value, byte[] key) {
        encode(value);
        try {
            hmacSha256.init(new SecretKeySpec(key, SigningAlgorithm.HMAC_SHA256.getAlgorithmName()));
            hmacSha256.update(encoded, 0, encodedLength);
            hmacSha256.doFinal(hmacOutput, 0);
        } catch (InvalidKeyException | ShortBufferException e) {
            throw new RuntimeException("Unable to calculate a request signature: " + e.getMessage(), e);
        }
        return hmacOutput;
    }

    /**
     * Returns {@code bytes} as a lowercase hexadecimal string.
     */
    public String hex(byte[] bytes) {
        char[] out = bytes.length * 2 <= hexOutput.length ? hexOutput : new char[bytes.length * 2];
        writeHex(bytes, out);
        return new String(out, 0, bytes.length * 2);
    }

    /**
     * Appends {@code bytes} to {@code out} as lowercase hexadecimal.
     */
    public void appendHex(byte[] bytes, StringBuilder out) {
        char[] hex = bytes.length * 2 <= hexOutput.length ? hexOutput : new char[bytes.length * 2];
        writeHex(bytes, hex);
        out.append(hex, 0, bytes.length * 2);
    }

    /**
     * Empties the header list.
     */
    public void clearHeaders() {
        Arrays.fill(headerNames, 0, headerCount, null);
        Arrays.fill(headerValues, 0, headerCount, null);
        headerCount = 0;
    }

    /**
     * Adds a header to the list being canonicalized. Call {@link #sortHeaders()} once all headers are added.
     */
    public void addHeader(String lowercaseName, List<String> values) {
        if (headerCount == headerNames.length) {
            headerNames = Arrays.copyOf(headerNames, headerCount * 2);
            headerValues = Arrays.copyOf(headerValues, headerCount * 2);
        }
        headerNames[headerCount] = lowercaseName;
        headerValues[headerCount] = values;
        headerCount++;
    }

    /**
     * Sorts the added headers by name. The sort is stable, so headers with equal names keep the order they were added in.
     * It takes O(n log n) time for any input, and linear time without allocating for input that is already sorted.
     */
    public void sortHeaders() {
        // Headers arrive in String.CASE_INSENSITIVE_ORDER. For ASCII names that equals the compareTo order of the
        // lowercased names, so they arrive sorted and this returns after one scan. Non-ASCII names can arrive in any
        // order, so the sort must not assume nearly sorted input.
        if (headersSorted()) {
            return;
        }
        sortHeadersByIndex();
    }

    private boolean headersSorted() {
        for (int i = 1; i < headerCount; i++) {
            if (headerNames[i - 1].compareTo(headerNames[i]) > 0) {
                return false;
            }
        }
        return true;
    }

    private void sortHeadersByIndex() {
        String[] names = headerNames;
        List<?>[] values = headerValues;
        Integer[] order = new Integer[headerCount];
        for (int i = 0; i < headerCount; i++) {
            order[i] = i;
        }
        // Arrays.sort on objects is a stable merge sort, so equal names keep the order they were added in.
        Arrays.sort(order, (a, b) -> names[a].compareTo(names[b]));
        String[] sortedNames = new String[names.length];
        List<?>[] sortedValues = new List<?>[values.length];
        for (int i = 0; i < headerCount; i++) {
            sortedNames[i] = names[order[i]];
            sortedValues[i] = values[order[i]];
        }
        headerNames = sortedNames;
        headerValues = sortedValues;
    }

    public int headerCount() {
        return headerCount;
    }

    public String headerName(int index) {
        return headerNames[index];
    }

    @SuppressWarnings("unchecked")
    public List<String> headerValues(int index) {
        return (List<String>) headerValues[index];
    }

    private byte[] finishSha256() {
        try {
            sha256.digest(sha256Output, 0, SHA256_LENGTH);
        } catch (DigestException e) {
            throw new RuntimeException("Unable to compute hash while signing request: " + e.getMessage(), e);
        }
        return sha256Output;
    }

    /**
     * Writes the UTF-8 encoding of {@code value} to {@link #encoded}. Signing input is almost always ASCII, which is
     * copied directly; anything else goes through the UTF-8 encoder.
     */
    private void encode(CharSequence value) {
        int length = value.length();
        if (encoded.length < length) {
            encoded = new byte[Math.max(length, encoded.length * 2)];
        }
        if (chars.length < length) {
            chars = new char[Math.max(length, chars.length * 2)];
        }
        copyChars(value, length);
        for (int i = 0; i < length; i++) {
            char c = chars[i];
            if (c >= 0x80) {
                byte[] utf8 = value.toString().getBytes(StandardCharsets.UTF_8);
                if (encoded.length < utf8.length) {
                    encoded = new byte[utf8.length];
                }
                System.arraycopy(utf8, 0, encoded, 0, utf8.length);
                encodedLength = utf8.length;
                encodedUsed = Math.max(encodedUsed, encodedLength);
                return;
            }
            encoded[i] = (byte) c;
        }
        encodedLength = length;
        encodedUsed = Math.max(encodedUsed, encodedLength);
    }

    private void copyChars(CharSequence value, int length) {
        if (value instanceof StringBuilder) {
            ((StringBuilder) value).getChars(0, length, chars, 0);
        } else if (value instanceof String) {
            ((String) value).getChars(0, length, chars, 0);
        } else {
            for (int i = 0; i < length; i++) {
                chars[i] = value.charAt(i);
            }
        }
    }

    /**
     * Returns the pool size: 32, or the number of processors rounded up to a power of two on hosts with more than 32.
     */
    static int poolSize(int availableProcessors) {
        if (availableProcessors <= 32) {
            return 32;
        }
        return Integer.highestOneBit(availableProcessors - 1) << 1;
    }

    private static void writeHex(byte[] bytes, char[] out) {
        for (int i = 0; i < bytes.length; i++) {
            out[2 * i] = HEX_DIGITS[(bytes[i] >>> 4) & 0x0F];
            out[2 * i + 1] = HEX_DIGITS[bytes[i] & 0x0F];
        }
    }

    @SdkTestInternalApi
    byte[] encodedBuffer() {
        return encoded;
    }

    @SdkTestInternalApi
    char[] charBuffer() {
        return chars;
    }

    @SdkTestInternalApi
    void clear() {
        Arrays.fill(encoded, 0, encodedUsed, (byte) 0);
        Arrays.fill(chars, 0, Math.min(encodedUsed, chars.length), '\0');
        encodedLength = 0;
        encodedUsed = 0;
        if (encoded.length > MAX_RETAINED_TEXT_CAPACITY || chars.length > MAX_RETAINED_TEXT_CAPACITY) {
            encoded = new byte[INITIAL_TEXT_CAPACITY];
            chars = new char[INITIAL_TEXT_CAPACITY];
        }
        // Overwrite the used characters: setLength past the current length pads with '\0'.
        int textLength = Math.max(textUsed, text.length());
        text.setLength(0);
        text.setLength(textLength);
        text.setLength(0);
        textUsed = 0;
        if (text.capacity() > MAX_RETAINED_TEXT_CAPACITY) {
            text.trimToSize();
            text.ensureCapacity(INITIAL_TEXT_CAPACITY);
        }
        clearHeaders();
        if (headerNames.length > MAX_RETAINED_HEADER_CAPACITY) {
            headerNames = new String[INITIAL_HEADER_CAPACITY];
            headerValues = new List<?>[INITIAL_HEADER_CAPACITY];
        }
        sha256.reset();
        hmacSha256.reset();
    }
}
