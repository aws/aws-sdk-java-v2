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

import static software.amazon.awssdk.checksums.DefaultChecksumAlgorithm.SHA256;
import static software.amazon.awssdk.http.auth.aws.internal.signer.FlexibleChecksummer.option;
import static software.amazon.awssdk.http.auth.aws.internal.signer.util.SignerUtils.getBinaryRequestPayloadStream;
import static software.amazon.awssdk.http.auth.aws.signer.SignerConstant.X_AMZ_CONTENT_SHA256;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import org.reactivestreams.Publisher;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.auth.aws.internal.signer.util.SigningScratch;
import software.amazon.awssdk.utils.BinaryUtils;

/**
 * A checksummer that places the SHA-256 of the payload in the x-amz-content-sha256 header. It produces the same header as a
 * {@link FlexibleChecksummer} with only the SHA-256 option, and hashes a synchronous payload with pooled scratch memory.
 */
@SdkInternalApi
@ThreadSafe
final class Sha256Checksummer implements Checksummer {
    private static final Sha256Checksummer INSTANCE = new Sha256Checksummer();

    private Sha256Checksummer() {
    }

    static Sha256Checksummer create() {
        return INSTANCE;
    }

    @Override
    public void checksum(ContentStreamProvider payload, SdkHttpRequest.Builder request) {
        String checksum;
        SigningScratch scratch = SigningScratch.acquire();
        try {
            checksum = sha256Hex(payload, scratch);
        } finally {
            scratch.release();
        }
        request.putHeader(X_AMZ_CONTENT_SHA256, checksum);
    }

    @Override
    public CompletableFuture<Publisher<ByteBuffer>> checksum(Publisher<ByteBuffer> payload, SdkHttpRequest.Builder request) {
        return new FlexibleChecksummer(
            NoOpPayloadChecksumStore.create(),
            option().headerName(X_AMZ_CONTENT_SHA256).algorithm(SHA256).formatter(BinaryUtils::toHex).build()
        ).checksum(payload, request);
    }

    /**
     * Returns the lowercase hex SHA-256 of the payload; a null payload hashes as empty.
     */
    static String sha256Hex(ContentStreamProvider payload, SigningScratch scratch) {
        return payload == null ? scratch.hex(scratch.sha256("")) : scratch.hex(hash(payload, scratch));
    }

    private static byte[] hash(ContentStreamProvider payload, SigningScratch scratch) {
        InputStream payloadStream = getBinaryRequestPayloadStream(payload);
        try {
            return scratch.sha256(payloadStream);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
