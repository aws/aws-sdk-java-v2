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

package software.amazon.awssdk.services.sso.auth;

import static software.amazon.awssdk.utils.Validate.isTrue;
import static software.amazon.awssdk.utils.Validate.notNull;
import static software.amazon.awssdk.utils.cache.CachedSupplier.StaleValueBehavior.ALLOW;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.token.credentials.SdkTokenExpiredException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.useragent.BusinessMetricFeatureId;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
import software.amazon.awssdk.services.sso.SsoClient;
import software.amazon.awssdk.services.sso.internal.SessionCredentialsHolder;
import software.amazon.awssdk.services.sso.model.GetRoleCredentialsRequest;
import software.amazon.awssdk.services.sso.model.RoleCredentials;
import software.amazon.awssdk.services.sso.model.UnauthorizedException;
import software.amazon.awssdk.utils.SdkAutoCloseable;
import software.amazon.awssdk.utils.StringUtils;
import software.amazon.awssdk.utils.ToString;
import software.amazon.awssdk.utils.builder.CopyableBuilder;
import software.amazon.awssdk.utils.builder.ToCopyableBuilder;
import software.amazon.awssdk.utils.cache.CacheRefreshUtils;
import software.amazon.awssdk.utils.cache.CachedSupplier;
import software.amazon.awssdk.utils.cache.NonBlocking;
import software.amazon.awssdk.utils.cache.RefreshResult;

/**
 * An implementation of {@link AwsCredentialsProvider} that periodically sends a {@link GetRoleCredentialsRequest} to the AWS
 * Single Sign-On Service to maintain short-lived sessions to use for authentication. These sessions are updated using a single
 * calling thread (by default) or asynchronously (if {@link Builder#asyncCredentialUpdateEnabled(Boolean)} is set).
 *
 * If the credentials are not successfully updated before expiration, calls to {@link #resolveCredentials()} will block until
 * they are updated successfully.
 *
 * <p>If the SSO token has expired and cannot be refreshed, the provider keeps returning the cached role credentials until they
 * expire or a service rejects them, and then throws the error from the request supplier. See
 * {@link Builder#refreshRequest(Supplier)}. To refresh the SSO session, run {@code aws sso login}.
 *
 * Users of this provider must {@link #close()} it when they are finished using it.
 *
 * This is created using {@link SsoCredentialsProvider#builder()}.
 */
@SdkPublicApi
public final class SsoCredentialsProvider implements AwsCredentialsProvider, SdkAutoCloseable,
                                                     ToCopyableBuilder<SsoCredentialsProvider.Builder, SsoCredentialsProvider> {
    private static final String PROVIDER_NAME = BusinessMetricFeatureId.CREDENTIALS_SSO.value();

    private static final Duration DEFAULT_STALE_TIME = Duration.ofMinutes(1);

    private static final String ASYNC_THREAD_NAME = "sdk-sso-credentials-provider";
    private static final String CLASS_NAME = "SsoCredentialsProvider";

    private final Supplier<GetRoleCredentialsRequest> getRoleCredentialsRequestSupplier;
    private final String sourceChain;
    private final String providerName;

    private final SsoClient ssoClient;
    private final Duration staleTime;
    private final Duration prefetchTime;

    private final CachedSupplier<SessionCredentialsHolder> credentialCache;

    private final Boolean asyncCredentialUpdateEnabled;

    /**
     * @see #builder()
     */
    private SsoCredentialsProvider(BuilderImpl builder) {
        this.ssoClient = notNull(builder.ssoClient, "SSO client must not be null.");
        this.getRoleCredentialsRequestSupplier = builder.getRoleCredentialsRequestSupplier;

        this.staleTime = Optional.ofNullable(builder.staleTime).orElse(DEFAULT_STALE_TIME);
        this.prefetchTime = builder.prefetchTime;
        if (this.prefetchTime != null) {
            isTrue(this.staleTime.compareTo(this.prefetchTime) <= 0,
                   "staleTime (%s) must be less than or equal to prefetchTime (%s).", this.staleTime, this.prefetchTime);
        }
        this.sourceChain = builder.sourceChain;

        this.providerName = StringUtils.isEmpty(builder.sourceChain)
            ? PROVIDER_NAME 
            : builder.sourceChain + "," + PROVIDER_NAME;

        this.asyncCredentialUpdateEnabled = builder.asyncCredentialUpdateEnabled;
        CachedSupplier.Builder<SessionCredentialsHolder> cacheBuilder =
            CachedSupplier.builder(this::updateSsoCredentials)
                          .cachedValueName(ToString.create(CLASS_NAME))
                          .staleValueBehavior(ALLOW)
                          .prefetchJitterEnabled(false)
                          .nonRecoverableErrorPredicate(SsoCredentialsProvider::isNonRecoverableError)
                          .nonRecoverableWhenExpiredErrorPredicate(SsoCredentialsProvider::isExpiredSsoToken);
        if (builder.asyncCredentialUpdateEnabled) {
            cacheBuilder.prefetchStrategy(new NonBlocking(ASYNC_THREAD_NAME));
        }

        this.credentialCache = cacheBuilder.build();
    }

    /**
     * Returns {@code true} for refresh failures that are non-recoverable whether or not role credentials are cached: SSO
     * rejected the token ({@link UnauthorizedException}), or the token is missing or malformed (an
     * {@link ExpiredTokenException} that is not for an expired token, see {@link #isExpiredSsoToken(RuntimeException)}).
     */
    private static boolean isNonRecoverableError(RuntimeException e) {
        return e instanceof UnauthorizedException || (e instanceof ExpiredTokenException && !isExpiredSsoToken(e));
    }

    /**
     * Returns {@code true} if the refresh failed because the SSO token has expired and could not be refreshed. The failure is
     * non-recoverable only once the cached role credentials have expired: until then they still authorize requests, so they
     * are used, and the refresh backoff applies.
     */
    private static boolean isExpiredSsoToken(RuntimeException e) {
        return e instanceof SdkTokenExpiredException
               || (e instanceof ExpiredTokenException && e.getCause() instanceof SdkTokenExpiredException);
    }

    /**
     * Update the expiring session SSO credentials by calling SSO. Invoked by {@link CachedSupplier} when the credentials
     * are close to expiring.
     */
    private RefreshResult<SessionCredentialsHolder> updateSsoCredentials() {
        SessionCredentialsHolder credentials = getUpdatedCredentials(ssoClient);
        Instant actualTokenExpiration = credentials.sessionCredentialsExpiration();

        Instant now = Instant.now();
        Duration effectivePrefetchWindow = CacheRefreshUtils.computePrefetchWindow(actualTokenExpiration, prefetchTime, now);

        return RefreshResult.builder(credentials)
                            .staleTime(actualTokenExpiration.minus(staleTime))
                            .prefetchTime(actualTokenExpiration.minus(effectivePrefetchWindow))
                            .expiration(actualTokenExpiration)
                            .build();
    }

    private SessionCredentialsHolder getUpdatedCredentials(SsoClient ssoClient) {
        GetRoleCredentialsRequest request = getRoleCredentialsRequestSupplier.get();
        notNull(request, "GetRoleCredentialsRequest can't be null.");

        RoleCredentials roleCredentials = ssoClient.getRoleCredentials(request).roleCredentials();
        Instant expiration = roleCredentialsExpiration(roleCredentials);
        AwsSessionCredentials sessionCredentials = AwsSessionCredentials.builder()
                                                                        .accessKeyId(roleCredentials.accessKeyId())
                                                                        .secretAccessKey(roleCredentials.secretAccessKey())
                                                                        .sessionToken(roleCredentials.sessionToken())
                                                                        .accountId(request.accountId())
                                                                        .providerName(this.providerName)
                                                                        .build();
        return new SessionCredentialsHolder(sessionCredentials, expiration);
    }

    /**
     * Returns the expiration of the role credentials, or throws if the response has none. The SSO service model marks the
     * expiration as optional, and its default value of 0 (1970-01-01) is treated as missing too. The provider cannot cache
     * credentials without an expiration, so a response without one is a failed fetch or refresh.
     */
    private static Instant roleCredentialsExpiration(RoleCredentials roleCredentials) {
        if (roleCredentials == null) {
            throw SdkClientException.create("The SSO GetRoleCredentials response did not include role credentials (member "
                                            + "'roleCredentials').");
        }
        Long expiration = roleCredentials.expiration();
        if (expiration == null || expiration == 0) {
            throw SdkClientException.create("The SSO GetRoleCredentials response did not include an expiration for the role "
                                            + "credentials (member 'roleCredentials.expiration').");
        }
        return Instant.ofEpochMilli(expiration);
    }

    /**
     * The amount of time, relative to credential expiration, that defines the mandatory refresh window. When credentials are
     * within this window, all threads will block until the credentials are updated.
     */
    public Duration staleTime() {
        return staleTime;
    }

    /**
     * The amount of time, relative to credential expiration, that defines the advisory refresh window. When credentials are
     * within this window, the provider proactively attempts to refresh them.
     *
     * <p>Returns {@code null} if not configured, in which case the advisory refresh window is computed from each credential's
     * lifetime.
     */
    public Duration prefetchTime() {
        return prefetchTime;
    }

    /**
     * Get a builder for creating a custom {@link SsoCredentialsProvider}.
     */
    public static BuilderImpl builder() {
        return new BuilderImpl();
    }

    @Override
    public AwsCredentials resolveCredentials() {
        return credentialCache.get().sessionCredentials();
    }

    @Override
    public CompletableFuture<Void> invalidate(AwsCredentialsIdentity identity) {
        String rejectedAccessKeyId = identity.accessKeyId();
        credentialCache.invalidate(holder -> rejectedAccessKeyId.equals(holder.sessionCredentials().accessKeyId()));
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public void close() {
        credentialCache.close();
    }

    @Override
    public Builder toBuilder() {
        return new BuilderImpl(this);
    }

    /**
     * A builder for creating a custom {@link SsoCredentialsProvider}.
     */
    public interface Builder extends CopyableBuilder<Builder, SsoCredentialsProvider> {

        /**
         * Configure the {@link SsoClient} to use when calling SSO to update the session. This client should not be shut
         * down as long as this credentials provider is in use.
         */
        Builder ssoClient(SsoClient ssoclient);

        /**
         * Configure whether the provider should fetch credentials asynchronously in the background. When enabled, a
         * dedicated thread performs credential refreshes during the advisory refresh window (defined by
         * {@link #prefetchTime(Duration)}), so that callers are less likely to block waiting for credentials. Additional
         * resources (a thread) are used to maintain the provider.
         *
         * <p>Regardless of this setting, callers will block if credentials enter the mandatory refresh window (defined by
         * {@link #staleTime(Duration)}).
         *
         * <p>By default, this is disabled.</p>
         */
        Builder asyncCredentialUpdateEnabled(Boolean asyncCredentialUpdateEnabled);

        /**
         * Configure the amount of time, relative to credential expiration, that defines the mandatory refresh window. When
         * the cached credentials are within this window (i.e., their remaining lifetime is less than this duration), the
         * provider will block all callers until a refresh attempt completes. If the refresh attempt fails, the provider
         * returns the cached credentials and will not attempt another refresh until a backoff period has elapsed.
         *
         * <p>This value must be less than or equal to {@link #prefetchTime(Duration)}. Setting this equal to
         * {@code prefetchTime} effectively disables prefetch, causing all refreshes to be mandatory (blocking).
         *
         * <p>By default, this is 1 minute.</p>
         *
         * @param staleTime the duration before expiration that triggers mandatory (blocking) refresh
         */
        Builder staleTime(Duration staleTime);

        /**
         * Configure the amount of time, relative to credential expiration, that defines the advisory refresh window. When
         * the cached credentials are within this window (i.e., their remaining lifetime is less than this duration), the
         * provider will attempt to refresh them proactively. If the refresh fails, the provider returns the existing cached
         * credentials without error and will not attempt another refresh until a backoff period has elapsed. If the failure is
         * non-recoverable (for example, an expired SSO token or an {@code UnauthorizedException} from SSO, which require
         * running {@code aws sso login}), the error is raised immediately instead and no backoff is applied.
         *
         * <p>When {@link #asyncCredentialUpdateEnabled(Boolean)} is true, advisory refreshes happen in a background thread
         * and callers immediately receive the current cached credentials. When it is false, one caller will block to perform
         * the refresh while other callers receive the current cached credentials.
         *
         * <p>This value must be greater than or equal to {@link #staleTime(Duration)}. Setting this equal to
         * {@code staleTime} effectively disables prefetch, causing all refreshes to be mandatory (blocking).
         *
         * <p>If not explicitly set, the advisory refresh window is computed dynamically based on the credential's
         * remaining lifetime: 5 minutes for credentials with 20 minutes or less remaining, 15 minutes for 20-90
         * minutes remaining, and 60 minutes for 90+ minutes remaining. This dynamic window is recomputed on each
         * successful refresh.</p>
         *
         * @param prefetchTime the duration before expiration that triggers advisory (proactive) refresh
         */
        Builder prefetchTime(Duration prefetchTime);

        /**
         * Configure the {@link GetRoleCredentialsRequest} that should be periodically sent to the SSO service to update the
         * credentials.
         */
        Builder refreshRequest(GetRoleCredentialsRequest getRoleCredentialsRequest);

        /**
         * Similar to {@link #refreshRequest(GetRoleCredentialsRequest)}, but takes a {@link Supplier} to supply the request to
         * SSO.
         *
         * <p>If the supplier throws the error that the SDK's SSO token providers, such as {@code SsoOidcTokenProvider}, throw
         * when the SSO token has expired and cannot be refreshed, either directly or as the cause of an
         * {@link ExpiredTokenException}, the provider keeps returning the cached role credentials until they expire or a
         * service rejects them, and then throws that error.
         */
        Builder refreshRequest(Supplier<GetRoleCredentialsRequest> getRoleCredentialsRequestSupplier);

        /**
         * An optional string denoting previous credentials providers that are chained with this one. 
         * This method is primarily intended for use by AWS SDK internal components and should not be used directly by
         * external users.
         */
        Builder sourceChain(String sourceChain);

        /**
         * Create a {@link SsoCredentialsProvider} using the configuration applied to this builder.
         * @return
         */
        SsoCredentialsProvider build();

    }

    protected static final class BuilderImpl implements Builder {
        private Boolean asyncCredentialUpdateEnabled = false;
        private SsoClient ssoClient;
        private Duration staleTime;
        private Duration prefetchTime;
        private Supplier<GetRoleCredentialsRequest> getRoleCredentialsRequestSupplier;
        private String sourceChain;

        BuilderImpl() {

        }

        public BuilderImpl(SsoCredentialsProvider provider) {
            this.asyncCredentialUpdateEnabled = provider.asyncCredentialUpdateEnabled;
            this.ssoClient = provider.ssoClient;
            this.staleTime = provider.staleTime;
            this.prefetchTime = provider.prefetchTime;
            this.getRoleCredentialsRequestSupplier = provider.getRoleCredentialsRequestSupplier;
            this.sourceChain = provider.sourceChain;
        }

        @Override
        public Builder ssoClient(SsoClient ssoClient) {
            this.ssoClient = ssoClient;
            return this;
        }

        @Override
        public Builder asyncCredentialUpdateEnabled(Boolean asyncCredentialUpdateEnabled) {
            this.asyncCredentialUpdateEnabled = asyncCredentialUpdateEnabled;
            return this;
        }

        @Override
        public Builder staleTime(Duration staleTime) {
            this.staleTime = staleTime;
            return this;
        }

        @Override
        public Builder prefetchTime(Duration prefetchTime) {
            this.prefetchTime = prefetchTime;
            return this;
        }

        @Override
        public Builder refreshRequest(GetRoleCredentialsRequest getRoleCredentialsRequest) {
            return refreshRequest(() -> getRoleCredentialsRequest);
        }

        @Override
        public Builder refreshRequest(Supplier<GetRoleCredentialsRequest> getRoleCredentialsRequestSupplier) {
            this.getRoleCredentialsRequestSupplier = getRoleCredentialsRequestSupplier;
            return this;
        }

        @Override
        public Builder sourceChain(String sourceChain) {
            this.sourceChain = sourceChain;
            return this;
        }

        @Override
        public SsoCredentialsProvider build() {
            return new SsoCredentialsProvider(this);
        }

    }
}
