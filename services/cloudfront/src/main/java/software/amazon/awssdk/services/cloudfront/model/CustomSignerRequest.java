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

package software.amazon.awssdk.services.cloudfront.model;

import java.nio.file.Path;
import java.security.PrivateKey;
import java.time.Instant;
import java.util.Objects;
import software.amazon.awssdk.annotations.Immutable;
import software.amazon.awssdk.annotations.NotThreadSafe;
import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.services.cloudfront.internal.utils.SigningUtils;
import software.amazon.awssdk.services.cloudfront.utils.SigningHashAlgorithm;
import software.amazon.awssdk.utils.Validate;
import software.amazon.awssdk.utils.builder.CopyableBuilder;
import software.amazon.awssdk.utils.builder.ToCopyableBuilder;

/**
 * Request to generate CloudFront signed URLs or signed cookies with a custom policy
 */
@Immutable
@ThreadSafe
@SdkPublicApi
public final class CustomSignerRequest implements CloudFrontSignerRequest,
                                                  ToCopyableBuilder<CustomSignerRequest.Builder, CustomSignerRequest> {
    private final String resourceUrl;
    private final PrivateKey privateKey;
    private final String keyPairId;
    private final Instant expirationDate;
    private final Instant activeDate;
    private final String ipRange;
    private final String resourceUrlPattern;
    private final SigningHashAlgorithm hashAlgorithm;

    private CustomSignerRequest(DefaultBuilder builder) {
        this.resourceUrl = Validate.notNull(builder.resourceUrl, "resourceUrl must not be null");
        this.privateKey = builder.privateKey;
        this.keyPairId = builder.keyPairId;
        this.expirationDate = builder.expirationDate;
        this.activeDate = builder.activeDate;
        this.ipRange = builder.ipRange;
        this.resourceUrlPattern = builder.resourceUrlPattern;
        this.hashAlgorithm = builder.hashAlgorithm != null ? builder.hashAlgorithm : SigningHashAlgorithm.SHA1;
    }

    /**
     * Create a builder that can be used to create a {@link CustomSignerRequest}
     */
    public static Builder builder() {
        return new DefaultBuilder();
    }

    @Override
    public Builder toBuilder() {
        return new DefaultBuilder(this);
    }

    @Override
    public String resourceUrl() {
        return resourceUrl;
    }

    @Override
    public PrivateKey privateKey() {
        return privateKey;
    }

    @Override
    public String keyPairId() {
        return keyPairId;
    }

    @Override
    public Instant expirationDate() {
        return expirationDate;
    }

    /**
     * Returns the active date, before which users will not yet be able to use the signed URL/cookie to access your private
     * content
     */
    public Instant activeDate() {
        return activeDate;
    }

    /**
     * Returns the IP range of the users allowed to access your private content
     */
    public String ipRange() {
        return ipRange;
    }

    /**
     * Returns the resource URL pattern used in the policy, or null if none was set, in which case the
     * {@link #resourceUrl()} value is used in the policy
     */
    public String resourceUrlPattern() {
        return resourceUrlPattern;
    }

    @Override
    public SigningHashAlgorithm hashAlgorithm() {
        return hashAlgorithm;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }

        CustomSignerRequest cookie = (CustomSignerRequest) o;
        return Objects.equals(resourceUrl, cookie.resourceUrl)
               && Objects.equals(privateKey, cookie.privateKey)
               && Objects.equals(keyPairId, cookie.keyPairId)
               && Objects.equals(expirationDate, cookie.expirationDate)
               && Objects.equals(activeDate, cookie.activeDate)
               && Objects.equals(ipRange, cookie.ipRange)
               && Objects.equals(resourceUrlPattern, cookie.resourceUrlPattern)
               && hashAlgorithm == cookie.hashAlgorithm;
    }

    @Override
    public int hashCode() {
        int result = resourceUrl != null ? resourceUrl.hashCode() : 0;
        result = 31 * result + (privateKey != null ? privateKey.hashCode() : 0);
        result = 31 * result + (keyPairId != null ? keyPairId.hashCode() : 0);
        result = 31 * result + (expirationDate != null ? expirationDate.hashCode() : 0);
        result = 31 * result + (activeDate != null ? activeDate.hashCode() : 0);
        result = 31 * result + (ipRange != null ? ipRange.hashCode() : 0);
        result = 31 * result + (resourceUrlPattern != null ? resourceUrlPattern.hashCode() : 0);
        result = 31 * result + (hashAlgorithm != null ? hashAlgorithm.hashCode() : 0);
        return result;
    }

    @NotThreadSafe
    @SdkPublicApi
    public interface Builder extends CopyableBuilder<CustomSignerRequest.Builder, CustomSignerRequest> {

        /**
         * Configure the resource URL to be signed
         * <p>
         * The URL or path that uniquely identifies a resource within a
         * distribution. For standard distributions the resource URL will
         * be <tt>"http://" + distributionName + "/" + objectKey</tt>
         * (may also include URL parameters. For distributions with the
         * HTTPS required protocol, the resource URL must start with
         * <tt>"https://"</tt>
         * <p>
         * If {@link #resourceUrlPattern(String)} is not set, this value is also used as the resource in the policy.
         * CloudFront treats {@code *} (zero or more characters) and {@code ?} (exactly one character) in the policy
         * resource as wildcards, so a signed URL or signed cookies created from a URL that contains a wildcard grant
         * access to every URL that the wildcard matches, not only to this URL.
         * <p>
         * Before adding untrusted input to this URL, such as a user-supplied object key, reject or percent-encode
         * these characters in that input (for example, {@code *} as {@code %2A}). Note that
         * {@link java.net.URLEncoder} does not encode {@code *}. Do not percent-encode the {@code ?} that begins the
         * query string, because CloudFront reads it as the separator between the path and the query string. To grant
         * access to multiple resources on purpose, set {@link #resourceUrlPattern(String)} instead of putting a
         * wildcard in this URL.
         */
        Builder resourceUrl(String resourceUrl);

        /**
         * Configure the private key to be used to sign the policy.
         * Takes a PrivateKey object directly
         */
        Builder privateKey(PrivateKey privateKey);

        /**
         * Configure the private key to be used to sign the policy.
         * Takes a Path to the key file, and loads it to return a PrivateKey object
         */
        Builder privateKey(Path keyFile) throws Exception;

        /**
         * Configure the ID of the key pair stored in the AWS account
         */
        Builder keyPairId(String keyPairId);

        /**
         * Configure the expiration date of the signed URL or signed cookie
         */
        Builder expirationDate(Instant expirationDate);

        /**
         * Configure the active date of the signed URL or signed cookie - for custom policies (optional field)
         */
        Builder activeDate(Instant activeDate);

        /**
         * Configure the IP range of the signed URL or signed cookie - for custom policies (optional field)
         * <p>
         * The allowed IP address range of the client making the GET
         * request, in IPv4 CIDR form (e.g. 192.168.0.1/24).
         * IPv6 format is not supported.
         */
        Builder ipRange(String ipRange);

        /**
         * Configure the resource URL pattern to be used in the policy
         * <p>
         * For custom policies, this specifies the URL pattern that determines which files
         * can be accessed with this signed URL or these signed cookies. This can include the
         * wildcard characters {@code *} (zero or more characters) and {@code ?} (exactly one
         * character) to grant access to multiple files or paths.
         * <p>
         * If not specified, the {@link #resourceUrl(String)} value is used in the policy as is,
         * and CloudFront still treats any {@code *} or {@code ?} in it as a wildcard.
         */
        Builder resourceUrlPattern(String resourceUrlPattern);

        /**
         * Configure the hash algorithm used to sign the policy. Defaults to {@link SigningHashAlgorithm#SHA1}.
         */
        Builder hashAlgorithm(SigningHashAlgorithm hashAlgorithm);
    }

    private static final class DefaultBuilder implements Builder {
        private String resourceUrl;
        private PrivateKey privateKey;
        private String keyPairId;
        private Instant expirationDate;
        private Instant activeDate;
        private String ipRange;
        private String resourceUrlPattern;
        private SigningHashAlgorithm hashAlgorithm;

        private DefaultBuilder() {
        }

        private DefaultBuilder(CustomSignerRequest request) {
            this.resourceUrl = request.resourceUrl;
            this.privateKey = request.privateKey;
            this.keyPairId = request.keyPairId;
            this.expirationDate = request.expirationDate;
            this.activeDate = request.activeDate;
            this.ipRange = request.ipRange;
            this.resourceUrlPattern = request.resourceUrlPattern;
            this.hashAlgorithm = request.hashAlgorithm;
        }

        @Override
        public Builder resourceUrl(String resourceUrl) {
            this.resourceUrl = resourceUrl;
            return this;
        }

        @Override
        public Builder privateKey(PrivateKey privateKey) {
            this.privateKey = privateKey;
            return this;
        }

        @Override
        public Builder privateKey(Path keyFile) throws Exception {
            this.privateKey = SigningUtils.loadPrivateKey(keyFile);
            return this;
        }

        @Override
        public Builder keyPairId(String keyPairId) {
            this.keyPairId = keyPairId;
            return this;
        }

        @Override
        public Builder expirationDate(Instant expirationDate) {
            this.expirationDate = expirationDate;
            return this;
        }

        @Override
        public Builder activeDate(Instant activeDate) {
            this.activeDate = activeDate;
            return this;
        }

        @Override
        public Builder ipRange(String ipRange) {
            this.ipRange = ipRange;
            return this;
        }

        @Override
        public Builder resourceUrlPattern(String resourceUrlPattern) {
            this.resourceUrlPattern = resourceUrlPattern;
            return this;
        }

        @Override
        public Builder hashAlgorithm(SigningHashAlgorithm hashAlgorithm) {
            this.hashAlgorithm = hashAlgorithm;
            return this;
        }

        @Override
        public CustomSignerRequest build() {
            return new CustomSignerRequest(this);
        }
    }

}
