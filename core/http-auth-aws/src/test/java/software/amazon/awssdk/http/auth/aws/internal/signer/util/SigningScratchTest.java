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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.utils.BinaryUtils;

class SigningScratchTest {

    @ParameterizedTest
    @ValueSource(strings = {"", "GET\n/\n\nhost:localhost\n\nhost\nabc", "caf\u00e9 \u20ac \uD83D\uDE00"})
    void sha256_ofText_matchesSha256OfUtf8Bytes(String text) throws Exception {
        byte[] expected = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));

        SigningScratch scratch = SigningScratch.acquire();
        try {
            assertThat(scratch.sha256(text)).isEqualTo(expected);
        } finally {
            scratch.release();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 4095, 4096, 4097, 20_000})
    void sha256_ofStream_matchesSha256OfBytes(int length) throws Exception {
        byte[] payload = new byte[length];
        new Random(length).nextBytes(payload);
        byte[] expected = MessageDigest.getInstance("SHA-256").digest(payload);

        SigningScratch scratch = SigningScratch.acquire();
        try {
            assertThat(scratch.sha256(new ByteArrayInputStream(payload))).isEqualTo(expected);
        } finally {
            scratch.release();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"AWS4-HMAC-SHA256\n20130524T000000Z\nscope\nabc", "\u00fcn\u00efcode"})
    void hmacSha256_matchesMac(String text) throws Exception {
        byte[] key = "a-signing-key-of-some-length-32b".getBytes(StandardCharsets.UTF_8);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        byte[] expected = mac.doFinal(text.getBytes(StandardCharsets.UTF_8));

        SigningScratch scratch = SigningScratch.acquire();
        try {
            assertThat(scratch.hmacSha256(text, key)).isEqualTo(expected);
        } finally {
            scratch.release();
        }
    }

    @Test
    void hex_andAppendHex_matchBinaryUtilsToHex() {
        byte[] bytes = new byte[32];
        new Random(1).nextBytes(bytes);
        StringBuilder appended = new StringBuilder("prefix:");

        SigningScratch scratch = SigningScratch.acquire();
        try {
            assertThat(scratch.hex(bytes)).isEqualTo(BinaryUtils.toHex(bytes));
            assertThat(scratch.hex(new byte[100])).isEqualTo(BinaryUtils.toHex(new byte[100]));
            scratch.appendHex(bytes, appended);
        } finally {
            scratch.release();
        }
        assertThat(appended.toString()).isEqualTo("prefix:" + BinaryUtils.toHex(bytes));
    }

    @ParameterizedTest
    @CsvSource({"1,32", "8,32", "32,32", "33,64", "64,64", "96,128", "192,256"})
    void poolSize_scalesWithProcessorsOnlyAbove32(int processors, int expected) {
        assertThat(SigningScratch.poolSize(processors)).isEqualTo(expected);
    }

    @Test
    void sortHeaders_ordersByNameAndKeepsEqualNamesInInsertionOrder() {
        List<String> first = Collections.singletonList("1");
        List<String> second = Collections.singletonList("2");
        SigningScratch scratch = SigningScratch.acquire();
        try {
            scratch.addHeader("x-b", first);
            scratch.addHeader("host", first);
            scratch.addHeader("content-type", first);
            scratch.addHeader("x-a", first);
            scratch.addHeader("x-b", second);
            scratch.sortHeaders();

            List<String> names = new ArrayList<>();
            for (int i = 0; i < scratch.headerCount(); i++) {
                names.add(scratch.headerName(i));
            }
            assertThat(names).containsExactly("content-type", "host", "x-a", "x-b", "x-b");
            assertThat(scratch.headerValues(3)).isSameAs(first);
            assertThat(scratch.headerValues(4)).isSameAs(second);
        } finally {
            scratch.release();
        }
    }

    @Test
    void addHeader_beyondInitialCapacity_keepsAllHeaders() {
        SigningScratch scratch = SigningScratch.acquire();
        try {
            for (int i = 0; i < 100; i++) {
                scratch.addHeader(String.format("h%03d", 99 - i), Collections.singletonList("v"));
            }
            scratch.sortHeaders();

            assertThat(scratch.headerCount()).isEqualTo(100);
            assertThat(scratch.headerName(0)).isEqualTo("h000");
            assertThat(scratch.headerName(99)).isEqualTo("h099");
        } finally {
            scratch.release();
        }
    }

    @Test
    void clear_afterSigningText_overwritesEncodedTextAndHeaders() {
        SigningScratch scratch = SigningScratch.acquire();
        try {
            scratch.sha256(scratch.text().append("x-amz-security-token:secret-token"));
            scratch.hmacSha256("caf\u00e9 secret-token", new byte[32]);
            scratch.addHeader("x-amz-security-token", Collections.singletonList("secret-token"));

            scratch.clear();

            assertThat(scratch.encodedBuffer()).containsOnly((byte) 0);
            assertThat(scratch.charBuffer()).containsOnly('\0');
            assertThat(scratch.headerCount()).isZero();
            assertThat(scratch.headerName(0)).isNull();
            assertThat(scratch.headerValues(0)).isNull();
        } finally {
            scratch.release();
        }
    }

    @Test
    void sha256_largerThanInitialBuffer_matchesSha256OfUtf8Bytes() throws Exception {
        char[] chars = new char[50_000];
        Arrays.fill(chars, 'a');
        String text = new String(chars);
        byte[] expected = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));

        SigningScratch scratch = SigningScratch.acquire();
        try {
            assertThat(scratch.sha256(text)).isEqualTo(expected);
        } finally {
            scratch.release();
        }
    }

    @Test
    void acquire_fromManyThreadsAtOnce_neverSharesAnInstance() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(64);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int task = 0; task < 64; task++) {
                String value = "value-" + task;
                results.add(executor.submit(() -> {
                    byte[] expected = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
                    for (int i = 0; i < 2_000; i++) {
                        SigningScratch scratch = SigningScratch.acquire();
                        try {
                            StringBuilder text = scratch.text().append(value);
                            Thread.yield();
                            if (!Arrays.equals(scratch.sha256(text), expected)) {
                                return false;
                            }
                        } finally {
                            scratch.release();
                        }
                    }
                    return true;
                }));
            }
            for (Future<Boolean> result : results) {
                assertThat(result.get(60, TimeUnit.SECONDS)).isTrue();
            }
        } finally {
            executor.shutdownNow();
        }
    }
}
