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

package software.amazon.awssdk.http.auth.aws.internal.signer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static software.amazon.awssdk.checksums.DefaultChecksumAlgorithm.SHA256;
import static software.amazon.awssdk.http.auth.aws.internal.signer.FlexibleChecksummer.option;
import static software.amazon.awssdk.http.auth.aws.signer.SignerConstant.X_AMZ_CONTENT_SHA256;

import io.reactivex.Flowable;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.utils.BinaryUtils;

class Sha256ChecksummerTest {

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 500, 4096, 12_305})
    void checksum_withPayload_matchesFlexibleSha256Checksummer(int length) {
        byte[] payload = new byte[length];
        new Random(length).nextBytes(payload);
        ContentStreamProvider provider = () -> new ByteArrayInputStream(payload);

        assertThat(sha256Header(Sha256Checksummer.create(), provider)).isEqualTo(sha256Header(flexibleSha256(), provider));
    }

    @Test
    void checksum_withNullPayload_matchesFlexibleSha256Checksummer() {
        assertThat(sha256Header(Sha256Checksummer.create(), null))
            .isEqualTo(sha256Header(flexibleSha256(), null))
            .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    }

    @Test
    void checksum_withAsyncPayload_matchesFlexibleSha256Checksummer() {
        byte[] payload = "{\"TableName\":\"t\"}".getBytes();
        SdkHttpRequest.Builder actual = request();
        SdkHttpRequest.Builder expected = request();

        Sha256Checksummer.create().checksum(Flowable.just(ByteBuffer.wrap(payload)), actual).join();
        flexibleSha256().checksum(Flowable.just(ByteBuffer.wrap(payload)), expected).join();

        assertThat(actual.firstMatchingHeader(X_AMZ_CONTENT_SHA256)).isEqualTo(expected.firstMatchingHeader(X_AMZ_CONTENT_SHA256))
                                                                       .isPresent();
    }

    @Test
    void checksum_whenPayloadReadFails_throwsUncheckedIOException() {
        IOException failure = new IOException("read failed");
        ContentStreamProvider provider = () -> new InputStream() {
            @Override
            public int read() throws IOException {
                throw failure;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                throw failure;
            }
        };

        assertThatThrownBy(() -> Sha256Checksummer.create().checksum(provider, request()))
            .isInstanceOf(UncheckedIOException.class)
            .hasCause(failure);
    }

    private static String sha256Header(Checksummer checksummer, ContentStreamProvider payload) {
        SdkHttpRequest.Builder request = request();
        checksummer.checksum(payload, request);
        return request.firstMatchingHeader(X_AMZ_CONTENT_SHA256).orElse(null);
    }

    private static FlexibleChecksummer flexibleSha256() {
        return new FlexibleChecksummer(
            NoOpPayloadChecksumStore.create(),
            option().headerName(X_AMZ_CONTENT_SHA256).algorithm(SHA256).formatter(BinaryUtils::toHex).build());
    }

    private static SdkHttpRequest.Builder request() {
        return SdkHttpRequest.builder().uri(URI.create("https://localhost")).method(SdkHttpMethod.POST);
    }
}
