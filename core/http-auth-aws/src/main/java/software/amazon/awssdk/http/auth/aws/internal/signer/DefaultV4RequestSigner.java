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

import static software.amazon.awssdk.http.auth.aws.internal.signer.util.SignerUtils.deriveSigningKey;
import static software.amazon.awssdk.http.auth.aws.signer.SignerConstant.AWS4_SIGNING_ALGORITHM;

import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.auth.aws.internal.signer.util.SigningScratch;
import software.amazon.awssdk.http.auth.aws.signer.SignerConstant;
import software.amazon.awssdk.utils.Logger;

/**
 * The default implementation of a v4-request-signer. It performs each step of the SigV4 signing process, but does not add the
 * signature or auth information to the request itself.
 * <p>
 * All signing information, such as signature, signing key, canonical request, etc. is present in result object that is returned.
 * This can be used by the caller to add the auth info to the request, such as adding the signature as a query parameter or
 * building an authorization header using the signature and canonical request headers.
 */
@SdkInternalApi
public final class DefaultV4RequestSigner implements V4RequestSigner {

    private static final Logger LOG = Logger.loggerFor(DefaultV4RequestSigner.class);

    private final V4Properties properties;
    private final String contentHash;

    public DefaultV4RequestSigner(V4Properties properties, String contentHash) {
        this.properties = properties;
        this.contentHash = contentHash;
    }

    @Override
    public V4RequestSigningResult sign(SdkHttpRequest.Builder requestBuilder) {
        V4CanonicalRequest canonicalRequest = createCanonicalRequest(requestBuilder, contentHash);
        byte[] signingKey = createSigningKey();
        String signature;
        SigningScratch scratch = SigningScratch.acquire();
        try {
            // The result exposes the canonical request, so keep it as signed: the caller may add headers to the builder.
            signature = computeSignature(scratch, canonicalRequest, true, properties.getCredentialScope(), signingKey);
        } finally {
            scratch.release();
        }
        // Step 5: Return the results (including signature) of request signing
        return new V4RequestSigningResult(contentHash, signingKey, signature, canonicalRequest, requestBuilder);
    }

    private V4CanonicalRequest createCanonicalRequest(SdkHttpRequest.Builder requestBuilder, String contentHash) {
        return new V4CanonicalRequest(requestBuilder, contentHash, new V4CanonicalRequest.Options(
            properties.shouldDoubleUrlEncode(),
            properties.shouldNormalizePath()
        ));
    }

    /**
     * Returns the signature for a canonical request: steps 1 to 4 of SigV4 signing. Uses the scratch for every
     * intermediate value. With {@code retainCanonicalRequest}, the canonical request also keeps its string, for callers
     * that hand the canonical request out after signing.
     */
    static String computeSignature(SigningScratch scratch, V4CanonicalRequest canonicalRequest,
                                   boolean retainCanonicalRequest, CredentialScope credentialScope, byte[] signingKey) {
        // Step 1: Create a canonical request
        StringBuilder canonicalRequestString = retainCanonicalRequest
                                               ? canonicalRequest.writeAndRetainCanonicalRequest(scratch)
                                               : canonicalRequest.writeCanonicalRequest(scratch);
        if (LOG.isLoggingLevelEnabled("debug")) {
            // Query and header values can hold credentials, so only allowlisted values are logged.
            LOG.debug(() -> "AWS4 Canonical Request: " + canonicalRequest.canonicalRequestForLogging());
        }
        // Step 2: Create a hash of the canonical request
        byte[] canonicalRequestHash = scratch.sha256(canonicalRequestString);
        // Step 3: Create a string to sign
        StringBuilder stringToSign = createSignString(scratch, credentialScope, canonicalRequestHash);
        // Step 4: Calculate the signature
        return scratch.hex(scratch.hmacSha256(stringToSign, signingKey));
    }

    private static StringBuilder createSignString(SigningScratch scratch, CredentialScope credentialScope,
                                                  byte[] canonicalRequestHash) {
        StringBuilder stringToSign = scratch.text();
        stringToSign.append(AWS4_SIGNING_ALGORITHM).append(SignerConstant.LINE_SEPARATOR)
                    .append(credentialScope.getDatetime()).append(SignerConstant.LINE_SEPARATOR)
                    .append(credentialScope.scope()).append(SignerConstant.LINE_SEPARATOR);
        int hashStart = stringToSign.length();
        scratch.appendHex(canonicalRequestHash, stringToSign);
        if (LOG.isLoggingLevelEnabled("debug")) {
            LOG.debug(() -> "AWS4 Canonical Request Hash: " + stringToSign.substring(hashStart));
            LOG.debug(() -> "AWS4 String to sign: " + stringToSign);
        }
        return stringToSign;
    }

    private byte[] createSigningKey() {
        return deriveSigningKey(properties.getCredentials(), properties.getCredentialScope());
    }
}
