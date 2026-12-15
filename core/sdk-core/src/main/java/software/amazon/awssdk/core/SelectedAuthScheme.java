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

package software.amazon.awssdk.core;

import java.util.concurrent.CompletableFuture;
import software.amazon.awssdk.annotations.SdkProtectedApi;
import software.amazon.awssdk.http.auth.spi.scheme.AuthSchemeOption;
import software.amazon.awssdk.http.auth.spi.signer.HttpSigner;
import software.amazon.awssdk.identity.spi.Identity;
import software.amazon.awssdk.identity.spi.IdentityProvider;
import software.amazon.awssdk.utils.Validate;


///
///  A container for the identity resolver, signer and auth option that we selected for use with this service call attempt.
/// ## The Hierarchy
/// ```
/// IDENTITY_PROVIDERS (IdentityProviders)
///     └── contains multiple IdentityProvider<T> instances
///             e.g., IdentityProvider<AwsCredentialsIdentity> for AWS credentials
///             e.g., IdentityProvider<TokenIdentity> for bearer tokens
///
/// AUTH_SCHEMES (Map<String, AuthScheme<?>>)
///     └── each AuthScheme knows:
///             - which IdentityProvider type it needs
///             - which HttpSigner to use
///
/// SELECTED_AUTH_SCHEME (SelectedAuthScheme<T>)
///     └── the chosen auth scheme, containing:
///             - identity: CompletableFuture<T>  ← the resolved identity!
///             - signer: HttpSigner<T>
///             - authSchemeOption: AuthSchemeOption
///             - identityProvider: IdentityProvider<T>  ← the provider that resolved the identity
/// ```
@SdkProtectedApi
public final class SelectedAuthScheme<T extends Identity> {
    private final CompletableFuture<? extends T> identity;
    private final HttpSigner<T> signer;
    private final AuthSchemeOption authSchemeOption;
    private final IdentityProvider<T> identityProvider;

    /**
     * @deprecated Use {@link #builder()} or {@link #toBuilder()} instead. Instances created with this constructor have no
     * identity provider, so they do not support invalidation on authentication errors or identity re-resolution per retry
     * attempt.
     */
    @Deprecated
    public SelectedAuthScheme(CompletableFuture<? extends T> identity,
                              HttpSigner<T> signer,
                              AuthSchemeOption authSchemeOption) {
        this.identity = Validate.paramNotNull(identity, "identity");
        this.signer = Validate.paramNotNull(signer, "signer");
        this.authSchemeOption = Validate.paramNotNull(authSchemeOption, "authSchemeOption");
        this.identityProvider = null;
    }

    private SelectedAuthScheme(BuilderImpl<T> builder) {
        this.identity = Validate.paramNotNull(builder.identity, "identity");
        this.signer = Validate.paramNotNull(builder.signer, "signer");
        this.authSchemeOption = Validate.paramNotNull(builder.authSchemeOption, "authSchemeOption");
        this.identityProvider = builder.identityProvider;
    }

    public CompletableFuture<? extends T> identity() {
        return identity;
    }

    public HttpSigner<T> signer() {
        return signer;
    }

    public AuthSchemeOption authSchemeOption() {
        return authSchemeOption;
    }

    /**
     * Returns the identity provider that resolved the {@link #identity()}, or null if it is unknown. When present, the SDK
     * uses it to invalidate the identity after an authentication error, and to resolve the identity again before each retry
     * attempt.
     */
    public IdentityProvider<T> identityProvider() {
        return identityProvider;
    }

    /**
     * Returns a builder initialized with the values from this instance, so that individual fields can be changed while the
     * rest are kept.
     */
    public Builder<T> toBuilder() {
        return new BuilderImpl<T>()
            .identity(this.identity)
            .signer(this.signer)
            .authSchemeOption(this.authSchemeOption)
            .identityProvider(this.identityProvider);
    }

    /**
     * Returns a new, empty builder for a {@link SelectedAuthScheme}.
     */
    public static <T extends Identity> Builder<T> builder() {
        return new BuilderImpl<>();
    }

    /**
     * A builder for a {@link SelectedAuthScheme}, created by {@link #builder()} or {@link #toBuilder()}. The identity, signer
     * and auth scheme option are required. The identity provider is optional.
     */
    public interface Builder<T extends Identity> {
        /**
         * Sets the future of the resolved identity for this auth scheme.
         */
        Builder<T> identity(CompletableFuture<? extends T> identity);

        /**
         * Sets the signer to use for this auth scheme.
         */
        Builder<T> signer(HttpSigner<T> signer);

        /**
         * Sets the auth scheme option, which contains the signer and identity properties.
         */
        Builder<T> authSchemeOption(AuthSchemeOption authSchemeOption);

        /**
         * Sets the identity provider that resolved the identity. The SDK uses it to invalidate the identity after an
         * authentication error, and to resolve the identity again, using the identity properties of the
         * {@link #authSchemeOption(AuthSchemeOption)}, before each retry attempt.
         *
         * <p>When an identity provider is set, the {@link #identity(CompletableFuture)} must have been resolved by it. A
         * retry attempt replaces the identity with one newly resolved from this provider.
         */
        Builder<T> identityProvider(IdentityProvider<T> identityProvider);

        /**
         * Returns a {@link SelectedAuthScheme} built from the values set on this builder.
         *
         * @throws NullPointerException if the identity, signer or auth scheme option is not set.
         */
        SelectedAuthScheme<T> build();
    }

    private static final class BuilderImpl<T extends Identity> implements Builder<T> {
        private CompletableFuture<? extends T> identity;
        private HttpSigner<T> signer;
        private AuthSchemeOption authSchemeOption;
        private IdentityProvider<T> identityProvider;

        @Override
        public Builder<T> identity(CompletableFuture<? extends T> identity) {
            this.identity = identity;
            return this;
        }

        @Override
        public Builder<T> signer(HttpSigner<T> signer) {
            this.signer = signer;
            return this;
        }

        @Override
        public Builder<T> authSchemeOption(AuthSchemeOption authSchemeOption) {
            this.authSchemeOption = authSchemeOption;
            return this;
        }

        @Override
        public Builder<T> identityProvider(IdentityProvider<T> identityProvider) {
            this.identityProvider = identityProvider;
            return this;
        }

        @Override
        public SelectedAuthScheme<T> build() {
            return new SelectedAuthScheme<>(this);
        }
    }
}
