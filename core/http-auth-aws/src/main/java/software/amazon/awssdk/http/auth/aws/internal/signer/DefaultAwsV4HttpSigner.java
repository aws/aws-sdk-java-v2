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

import static software.amazon.awssdk.http.auth.aws.internal.signer.util.ChecksumUtil.hasChecksumHeader;
import static software.amazon.awssdk.http.auth.aws.internal.signer.util.ChecksumUtil.isEventStreaming;
import static software.amazon.awssdk.http.auth.aws.internal.signer.util.ChecksumUtil.isPayloadSigning;
import static software.amazon.awssdk.http.auth.aws.internal.signer.util.ChecksumUtil.useChunkEncoding;
import static software.amazon.awssdk.http.auth.aws.internal.signer.util.CredentialUtils.sanitizeCredentials;
import static software.amazon.awssdk.http.auth.aws.internal.signer.util.OptionalDependencyLoaderUtil.getEventStreamV4PayloadSigner;
import static software.amazon.awssdk.http.auth.aws.internal.signer.util.SignerUtils.addDateHeader;
import static software.amazon.awssdk.http.auth.aws.internal.signer.util.SignerUtils.addHostHeader;
import static software.amazon.awssdk.http.auth.aws.internal.signer.util.SignerUtils.authorizationHeader;
import static software.amazon.awssdk.http.auth.aws.internal.signer.util.SignerUtils.deriveSigningKey;
import static software.amazon.awssdk.http.auth.aws.signer.SignerConstant.AUTHORIZATION;
import static software.amazon.awssdk.http.auth.aws.signer.SignerConstant.PRESIGN_URL_MAX_EXPIRATION_DURATION;
import static software.amazon.awssdk.http.auth.aws.signer.SignerConstant.UNSIGNED_PAYLOAD;
import static software.amazon.awssdk.http.auth.aws.signer.SignerConstant.X_AMZ_CONTENT_SHA256;
import static software.amazon.awssdk.http.auth.aws.signer.SignerConstant.X_AMZ_SECURITY_TOKEN;
import static software.amazon.awssdk.http.auth.aws.signer.SignerConstant.X_AMZ_TRAILER;
import static software.amazon.awssdk.http.auth.spi.signer.SdkInternalHttpSignerProperty.CHECKSUM_STORE;

import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import org.reactivestreams.Publisher;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.SdkTestInternalApi;
import software.amazon.awssdk.checksums.spi.ChecksumAlgorithm;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.auth.aws.internal.signer.util.ChecksumUtil;
import software.amazon.awssdk.http.auth.aws.internal.signer.util.CredentialUtils;
import software.amazon.awssdk.http.auth.aws.internal.signer.util.SigningScratch;
import software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner;
import software.amazon.awssdk.http.auth.spi.signer.AsyncSignRequest;
import software.amazon.awssdk.http.auth.spi.signer.AsyncSignedRequest;
import software.amazon.awssdk.http.auth.spi.signer.BaseSignRequest;
import software.amazon.awssdk.http.auth.spi.signer.PayloadChecksumStore;
import software.amazon.awssdk.http.auth.spi.signer.SignRequest;
import software.amazon.awssdk.http.auth.spi.signer.SignedRequest;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
import software.amazon.awssdk.identity.spi.AwsSessionCredentialsIdentity;
import software.amazon.awssdk.utils.Logger;

/**
 * An implementation of a {@link AwsV4HttpSigner} that uses properties to compose v4-signers in order to delegate signing of a
 * request and payload (if applicable) accordingly.
 */
@SdkInternalApi
public final class DefaultAwsV4HttpSigner implements AwsV4HttpSigner {

    private static final int DEFAULT_CHUNK_SIZE_IN_BYTES = 128 * 1024;
    private static final Logger LOG = Logger.loggerFor(DefaultAwsV4HttpSigner.class);
    private static final AtomicBoolean UNSIGNED_HTTP_PAYLOAD_WARNING_LOGGED = new AtomicBoolean(false);

    @SdkTestInternalApi
    static void resetUnsignedHttpPayloadWarning() {
        UNSIGNED_HTTP_PAYLOAD_WARNING_LOGGED.set(false);
    }

    @Override
    public SignedRequest sign(SignRequest<? extends AwsCredentialsIdentity> request) {
        SigningInputs inputs = new SigningInputs(request);
        if (inputs.isPlainHeaderSigning()) {
            return signWithHeader(request, inputs.isPayloadSigning);
        }
        Checksummer checksummer = checksummer(inputs, inputs.isPayloadSigning);
        V4Properties v4Properties = v4Properties(request);
        V4RequestSigner v4RequestSigner = v4RequestSigner(inputs, v4Properties);
        V4PayloadSigner payloadSigner = v4PayloadSigner(inputs, inputs.isPayloadSigning, v4Properties);

        return doSign(request, checksummer, v4RequestSigner, payloadSigner);
    }

    @Override
    public CompletableFuture<AsyncSignedRequest> signAsync(AsyncSignRequest<? extends AwsCredentialsIdentity> request) {
        SigningInputs inputs = new SigningInputs(request);
        Checksummer checksummer = asyncChecksummer(inputs);
        V4Properties v4Properties = v4Properties(request);
        V4RequestSigner v4RequestSigner = v4RequestSigner(inputs, v4Properties);
        V4PayloadSigner payloadSigner = v4PayloadAsyncSigner(inputs, v4Properties);

        return doSignAsync(request, checksummer, v4RequestSigner, payloadSigner);
    }

    /**
     * The signing properties and request headers that decide which checksummer, request signer, and payload signer a
     * request uses. Each is read from the request once.
     */
    private static final class SigningInputs {
        private final boolean isAnonymous;
        private final boolean isPayloadSigning;
        private final boolean isHttp;
        private final boolean isEventStreaming;
        private final boolean isChunkEncoding;
        private final boolean isTrailing;
        private final boolean isFlexible;
        private final ChecksumAlgorithm checksumAlgorithm;
        private final PayloadChecksumStore checksumStore;
        private final AuthLocation authLocation;
        private final Duration expirationDuration;

        private SigningInputs(BaseSignRequest<?, ? extends AwsCredentialsIdentity> request) {
            SdkHttpRequest httpRequest = request.request();
            this.isAnonymous = CredentialUtils.isAnonymous(request.identity());
            this.isPayloadSigning = isPayloadSigning(request);
            this.isHttp = !"https".equals(httpRequest.protocol());
            this.isEventStreaming = isEventStreaming(httpRequest);
            this.isChunkEncoding = request.requireProperty(CHUNK_ENCODING_ENABLED, false);
            this.isTrailing = httpRequest.firstMatchingHeader(X_AMZ_TRAILER).isPresent();
            this.checksumAlgorithm = request.property(CHECKSUM_ALGORITHM);
            this.isFlexible = request.hasProperty(CHECKSUM_ALGORITHM) && !hasChecksumHeader(request);
            this.checksumStore = checksumStore(request);
            this.authLocation = request.requireProperty(AUTH_LOCATION, AuthLocation.HEADER);
            this.expirationDuration = request.property(EXPIRATION_DURATION);
        }

        /**
         * Returns true when the request is signed in the Authorization header with a SHA-256 or unsigned payload hash and
         * no chunk encoding, flexible checksum, or event stream: the checksummer would only set x-amz-content-sha256 and
         * the payload signer would return the payload unchanged.
         */
        private boolean isPlainHeaderSigning() {
            return !isAnonymous && authLocation == AuthLocation.HEADER && expirationDuration == null && !isEventStreaming
                   && !isChunkEncoding && !isFlexible;
        }
    }

    /**
     * Signs a plain header-signing request (see {@link SigningInputs#isPlainHeaderSigning()}) in one sequence. It adds the
     * same headers in the same order as the composed {@link Checksummer}, {@link V4RequestSigner#header}, and
     * {@link V4PayloadSigner} steps, and computes the signature with the same {@link DefaultV4RequestSigner} code.
     */
    private static SignedRequest signWithHeader(SignRequest<? extends AwsCredentialsIdentity> request,
                                                boolean isPayloadSigning) {
        Clock signingClock = request.requireProperty(SIGNING_CLOCK, Clock.systemUTC());
        Instant signingInstant = signingClock.instant();
        AwsCredentialsIdentity credentials = sanitizeCredentials(request.identity());
        String regionName = request.requireProperty(REGION_NAME);
        String serviceSigningName = request.requireProperty(SERVICE_SIGNING_NAME);
        CredentialScope credentialScope = new CredentialScope(regionName, serviceSigningName, signingInstant);
        V4CanonicalRequest.Options options = new V4CanonicalRequest.Options(request.requireProperty(DOUBLE_URL_ENCODE, true),
                                                                            request.requireProperty(NORMALIZE_PATH, true));

        SdkHttpRequest.Builder requestBuilder = request.request().toBuilder();
        ContentStreamProvider payload = request.payload().orElse(null);

        SigningScratch scratch = SigningScratch.acquire();
        try {
            String contentHash = isPayloadSigning ? Sha256Checksummer.sha256Hex(payload, scratch) : UNSIGNED_PAYLOAD;
            requestBuilder.putHeader(X_AMZ_CONTENT_SHA256, contentHash);
            if (credentials instanceof AwsSessionCredentialsIdentity) {
                requestBuilder.putHeader(X_AMZ_SECURITY_TOKEN, ((AwsSessionCredentialsIdentity) credentials).sessionToken());
            }
            addHostHeader(requestBuilder);
            addDateHeader(requestBuilder, credentialScope.getDatetime());

            V4CanonicalRequest canonicalRequest = new V4CanonicalRequest(requestBuilder, contentHash, options);
            byte[] signingKey = deriveSigningKey(credentials, credentialScope);
            // The canonical request does not leave this method, so it does not need to keep its string.
            String signature = DefaultV4RequestSigner.computeSignature(scratch, canonicalRequest, false, credentialScope,
                                                                       signingKey);
            requestBuilder.putHeader(AUTHORIZATION, authorizationHeader(credentials.accessKeyId(), credentialScope.scope(),
                                                                        canonicalRequest.getSignedHeadersString(), signature));
        } finally {
            scratch.release();
        }

        return SignedRequest.builder()
                            .request(requestBuilder.build())
                            .payload(payload)
                            .build();
    }

    private static Checksummer checksummer(SigningInputs inputs, boolean isPayloadSigning) {
        return ChecksumUtil.checksummer(isPayloadSigning, inputs.isEventStreaming, inputs.isChunkEncoding, inputs.isTrailing,
                                        inputs.isFlexible, inputs.isAnonymous, inputs.checksumAlgorithm,
                                        inputs.checksumStore);
    }

    private static V4Properties v4Properties(BaseSignRequest<?, ? extends AwsCredentialsIdentity> request) {
        Clock signingClock = request.requireProperty(SIGNING_CLOCK, Clock.systemUTC());
        Instant signingInstant = signingClock.instant();
        AwsCredentialsIdentity credentials = sanitizeCredentials(request.identity());
        String regionName = request.requireProperty(REGION_NAME);
        String serviceSigningName = request.requireProperty(SERVICE_SIGNING_NAME);
        CredentialScope credentialScope = new CredentialScope(regionName, serviceSigningName, signingInstant);
        boolean doubleUrlEncode = request.requireProperty(DOUBLE_URL_ENCODE, true);
        boolean normalizePath = request.requireProperty(NORMALIZE_PATH, true);

        return V4Properties.builder()
                           .credentials(credentials)
                           .credentialScope(credentialScope)
                           .signingClock(signingClock)
                           .doubleUrlEncode(doubleUrlEncode)
                           .normalizePath(normalizePath)
                           .build();
    }

    private static V4RequestSigner v4RequestSigner(SigningInputs inputs, V4Properties v4Properties) {
        AuthLocation authLocation = inputs.authLocation;
        Duration expirationDuration = inputs.expirationDuration;

        if (inputs.isAnonymous) {
            return V4RequestSigner.anonymous(v4Properties);
        }

        Function<V4Properties, V4RequestSigner> requestSigner;
        switch (authLocation) {
            case HEADER:
                if (expirationDuration != null) {
                    throw new UnsupportedOperationException(
                        String.format("%s is not supported for %s.", EXPIRATION_DURATION, AuthLocation.HEADER));
                }
                requestSigner = V4RequestSigner::header;
                break;
            case QUERY_STRING:
                requestSigner = expirationDuration == null ? V4RequestSigner::query :
                                properties -> V4RequestSigner.presigned(properties,
                                                                        validateExpirationDuration(expirationDuration));
                break;
            default:
                throw new UnsupportedOperationException("Unsupported authLocation " + authLocation);
        }

        return requestSigner.apply(v4Properties);
    }

    // TODO: remove this once we consolidate the behavior for plaintext HTTP signing for sync and async
    private static Checksummer asyncChecksummer(SigningInputs inputs) {
        boolean shouldTreatAsUnsigned = asyncShouldTreatAsUnsigned(inputs);

        if (shouldTreatAsUnsigned && UNSIGNED_HTTP_PAYLOAD_WARNING_LOGGED.compareAndSet(false, true)) {
            LOG.warn(() -> "Sending an unsigned payload over plaintext HTTP for an asynchronously signed request with chunk "
                           + "encoding enabled. The request signature does not cover the body or any checksum trailer. "
                           + "Use HTTPS to sign the payload.");
        }

        // Treat the payload as unsigned if async should, otherwise use the normal check for payload signing.
        return checksummer(inputs, !shouldTreatAsUnsigned && inputs.isPayloadSigning);
    }

    // TODO: remove this once we consolidate the behavior for plaintext HTTP signing for sync and async
    private static boolean asyncShouldTreatAsUnsigned(SigningInputs inputs) {
        return inputs.isHttp && inputs.isPayloadSigning && inputs.isChunkEncoding;
    }

    /**
     * Returns the payload signer. {@code chunkPayloadSigning} decides chunk encoding; event streams always use
     * {@code inputs.isPayloadSigning}.
     */
    private static V4PayloadSigner v4PayloadSigner(SigningInputs inputs, boolean chunkPayloadSigning,
                                                   V4Properties properties) {
        if (inputs.isEventStreaming) {
            if (inputs.isPayloadSigning) {
                return getEventStreamV4PayloadSigner(
                    properties.getCredentials(),
                    properties.getCredentialScope(),
                    properties.getSigningClock()
                );
            }
            throw new UnsupportedOperationException("Unsigned payload is not supported with event-streaming.");
        }

        if (useChunkEncoding(chunkPayloadSigning, inputs.isChunkEncoding, inputs.isTrailing || inputs.isFlexible)) {
            return AwsChunkedV4PayloadSigner.builder()
                                            .credentialScope(properties.getCredentialScope())
                                            .chunkSize(DEFAULT_CHUNK_SIZE_IN_BYTES)
                                            .checksumStore(inputs.checksumStore)
                                            .checksumAlgorithm(inputs.checksumAlgorithm)
                                            .build();
        }

        return V4PayloadSigner.create();
    }

    // TODO: remove this once we consolidate the behavior for plaintext HTTP signing for sync and async
    private static V4PayloadSigner v4PayloadAsyncSigner(SigningInputs inputs, V4Properties properties) {
        // Event streams decide payload signing the same way as sync. Otherwise, async treats some plain HTTP requests as
        // unsigned to maintain current behavior.
        return v4PayloadSigner(inputs, !asyncShouldTreatAsUnsigned(inputs) && inputs.isPayloadSigning, properties);
    }

    private static SignedRequest doSign(SignRequest<? extends AwsCredentialsIdentity> request,
                                        Checksummer checksummer,
                                        V4RequestSigner requestSigner,
                                        V4PayloadSigner payloadSigner) {

        SdkHttpRequest.Builder requestBuilder = request.request().toBuilder();
        ContentStreamProvider requestPayload = request.payload().orElse(null);

        checksummer.checksum(requestPayload, requestBuilder);

        payloadSigner.beforeSigning(requestBuilder, requestPayload);

        V4RequestSigningResult requestSigningResult = requestSigner.sign(requestBuilder);

        ContentStreamProvider signedPayload = null;
        if (requestPayload != null) {
            signedPayload = payloadSigner.sign(requestPayload, requestSigningResult);
        }
        return SignedRequest.builder()
                            .request(requestSigningResult.getSignedRequest().build())
                            .payload(signedPayload)
                            .build();
    }

    private static CompletableFuture<AsyncSignedRequest> doSignAsync(AsyncSignRequest<? extends AwsCredentialsIdentity> request,
                                                                     Checksummer checksummer,
                                                                     V4RequestSigner requestSigner,
                                                                     V4PayloadSigner payloadSigner) {

        SdkHttpRequest.Builder requestBuilder = request.request().toBuilder();
        Publisher<ByteBuffer> requestPayload = request.payload().orElse(null);

        return checksummer.checksum(requestPayload, requestBuilder)
                          .thenCompose(checksummedPayload ->
                                           payloadSigner.beforeSigningAsync(requestBuilder, checksummedPayload))
                          .thenApply(p -> {
                              SdkHttpRequest.Builder requestToSign = p.left();
                              Publisher<ByteBuffer> payloadToSign = p.right().orElse(null);

                              V4RequestSigningResult requestSigningResult = requestSigner.sign(requestToSign);

                              Publisher<ByteBuffer> signedPayload = null;
                              if (payloadToSign != null) {
                                  signedPayload = payloadSigner.signAsync(payloadToSign, requestSigningResult);
                              }
                              return AsyncSignedRequest.builder()
                                                       .request(requestSigningResult.getSignedRequest().build())
                                                       .payload(signedPayload)
                                                       .build();
                          });
    }

    private static Duration validateExpirationDuration(Duration expirationDuration) {
        if (!isBetweenInclusive(Duration.ofSeconds(1), expirationDuration, PRESIGN_URL_MAX_EXPIRATION_DURATION)) {
            throw new IllegalArgumentException(
                "Requests that are pre-signed by SigV4 algorithm are valid for at least 1 second and at most 7" +
                " days. The expiration duration set on the current request [" + expirationDuration + "]" +
                " does not meet these bounds."
            );
        }
        return expirationDuration;
    }

    private static boolean isBetweenInclusive(Duration start, Duration x, Duration end) {
        return start.compareTo(x) <= 0 && x.compareTo(end) <= 0;
    }

    private static PayloadChecksumStore checksumStore(BaseSignRequest<?, ?> request) {
        PayloadChecksumStore cache = request.property(CHECKSUM_STORE);
        if (cache == null) {
            return NoOpPayloadChecksumStore.create();
        }
        return cache;
    }
}
