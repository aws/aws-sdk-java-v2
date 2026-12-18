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

package software.amazon.awssdk.services.signin.auth;

import static software.amazon.awssdk.utils.UserHomeDirectoryUtils.userHomeDirectory;
import static software.amazon.awssdk.utils.Validate.notNull;
import static software.amazon.awssdk.utils.Validate.paramNotBlank;
import static software.amazon.awssdk.utils.cache.CachedSupplier.StaleValueBehavior.ALLOW;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import software.amazon.awssdk.annotations.NotThreadSafe;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.core.SdkPlugin;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.useragent.BusinessMetricFeatureId;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.signin.SigninClient;
import software.amazon.awssdk.services.signin.SigninServiceClientConfiguration;
import software.amazon.awssdk.services.signin.internal.AccessTokenManager;
import software.amazon.awssdk.services.signin.internal.DpopAuthPlugin;
import software.amazon.awssdk.services.signin.internal.DpopIdentity;
import software.amazon.awssdk.services.signin.internal.InvalidLoginTokenException;
import software.amazon.awssdk.services.signin.internal.LoginAccessToken;
import software.amazon.awssdk.services.signin.internal.LoginCacheDirectorySystemSetting;
import software.amazon.awssdk.services.signin.internal.OnDiskTokenManager;
import software.amazon.awssdk.services.signin.model.AccessDeniedException;
import software.amazon.awssdk.services.signin.model.CreateOAuth2TokenRequest;
import software.amazon.awssdk.services.signin.model.CreateOAuth2TokenResponse;
import software.amazon.awssdk.services.signin.model.OAuth2ErrorCode;
import software.amazon.awssdk.services.signin.model.ValidationException;
import software.amazon.awssdk.utils.Logger;
import software.amazon.awssdk.utils.SdkAutoCloseable;
import software.amazon.awssdk.utils.StringUtils;
import software.amazon.awssdk.utils.ToString;
import software.amazon.awssdk.utils.Validate;
import software.amazon.awssdk.utils.builder.CopyableBuilder;
import software.amazon.awssdk.utils.builder.ToCopyableBuilder;
import software.amazon.awssdk.utils.cache.CacheRefreshUtils;
import software.amazon.awssdk.utils.cache.CachedSupplier;
import software.amazon.awssdk.utils.cache.NonBlocking;
import software.amazon.awssdk.utils.cache.RefreshResult;

/**
 * An implementation of {@link AwsCredentialsProvider} that loads and refreshes AWS Login Session credentials.
 * It periodically sends a {@link CreateOAuth2TokenRequest} to the AWS
 * Sign-On Service to refresh short-lived sessions to use for authentication. These sessions are updated using a single
 * calling thread (by default) or asynchronously (if {@link Builder#asyncCredentialUpdateEnabled(Boolean)} is set).
 * <p>
 * If the credentials are not successfully updated before expiration, calls to {@link #resolveCredentials()} will block until
 * they are updated successfully.
 * <p>
 * Users of this provider must {@link #close()} it when they are finished using it.
 * <p>
 * This is created using {@link LoginCredentialsProvider#builder()}.
 */
@SdkPublicApi
@ThreadSafe
public final class LoginCredentialsProvider implements
                                      AwsCredentialsProvider, SdkAutoCloseable,
                                      ToCopyableBuilder<LoginCredentialsProvider.Builder, LoginCredentialsProvider> {
    private static final Logger log = Logger.loggerFor(LoginCredentialsProvider.class);

    private static final String PROVIDER_NAME = BusinessMetricFeatureId.CREDENTIALS_LOGIN.value();

    private static final Duration DEFAULT_STALE_TIME = Duration.ofMinutes(1);
    private static final Path DEFAULT_TOKEN_LOCATION = Paths.get(userHomeDirectory(), ".aws", "login", "cache");

    private static final String ASYNC_THREAD_NAME = "sdk-login-credentials-provider";
    private static final String CLASS_NAME = "LoginCredentialsProvider";

    private final String loginSession;
    private final String sourceChain;
    private final String providerName;

    private final SigninClient signinClient;
    private final Duration staleTime;
    private final Duration prefetchTime;
    private final Path tokenCacheLocation;

    private final CachedSupplier<AwsCredentials> credentialCache;
    private final AccessTokenManager onDiskTokenManager;

    /**
     * The access key ID of the credentials most recently passed to {@link #invalidate(AwsCredentialsIdentity)}, or
     * {@code null} if there is no pending rejection. While the token cache file still holds this key, a refresh calls the
     * Sign-In service instead of returning the file's credentials. See {@link #updateSigninCredentials()}.
     */
    private final AtomicReference<String> rejectedAccessKeyId = new AtomicReference<>();

    private final Boolean asyncCredentialUpdateEnabled;

    /**
     *
     * @see #builder()
     */
    private LoginCredentialsProvider(BuilderImpl builder) {
        this.signinClient = notNull(builder.signinClient, "SigninClient must not be null.");
        this.loginSession = paramNotBlank(builder.loginSession, "LoginSession");

        this.staleTime = Optional.ofNullable(builder.staleTime).orElse(DEFAULT_STALE_TIME);
        this.prefetchTime = builder.prefetchTime;
        if (this.prefetchTime != null) {
            Validate.isTrue(this.staleTime.compareTo(this.prefetchTime) <= 0,
                            "staleTime (%s) must be less than or equal to prefetchTime (%s).", this.staleTime, this.prefetchTime);
        }
        this.sourceChain = builder.sourceChain;

        this.providerName = StringUtils.isEmpty(builder.sourceChain)
                            ? PROVIDER_NAME
                            : builder.sourceChain + "," + PROVIDER_NAME;

        this.tokenCacheLocation = Optional.ofNullable(builder.tokenCacheLocation).orElseGet(
            () -> new LoginCacheDirectorySystemSetting().getStringValue()
                                                        .map(p -> Paths.get(p))
                                                        .orElse(DEFAULT_TOKEN_LOCATION));

        this.onDiskTokenManager = OnDiskTokenManager.create(this.tokenCacheLocation, this.loginSession);

        this.asyncCredentialUpdateEnabled = builder.asyncCredentialUpdateEnabled;
        CachedSupplier.Builder<AwsCredentials> cacheBuilder =
            CachedSupplier.builder(this::updateSigninCredentials)
                          .cachedValueName(ToString.create(CLASS_NAME))
                          .staleValueBehavior(ALLOW)
                          .prefetchJitterEnabled(false)
                          .nonRecoverableErrorPredicate(LoginCredentialsProvider::isNonRecoverableError);
        if (builder.asyncCredentialUpdateEnabled) {
            cacheBuilder.prefetchStrategy(new NonBlocking(ASYNC_THREAD_NAME));
        }

        this.credentialCache = cacheBuilder.build();
    }

    /**
     * Update the expiring session Login credentials by calling the Signin Service. Invoked by {@link CachedSupplier} when the
     * credentials are close to expiring.
     */
    private RefreshResult<AwsCredentials> updateSigninCredentials() {
        // always re-load token from the disk in case it has been updated elsewhere
        LoginAccessToken tokenFromDisc = onDiskTokenManager.loadToken().orElseThrow(
            () -> InvalidLoginTokenException.create("Token cache file for login_session `" + loginSession + "` not found in "
                                                    + tokenCacheLocation + ". You must re-authenticate."));

        // OnDiskTokenManager already rejects a token without an expiration; this check is defensive.
        Instant currentExpirationTime = tokenFromDisc.getAccessToken().expirationTime().orElseThrow(
            () -> invalidToken("required member 'accessToken.expiresAt' not found", null));

        // A service rejected the credentials in the token file, so they must not be returned again, even if the token has
        // not reached its refresh window. If the file holds a different key (for example, another process refreshed it),
        // the rejection no longer applies and the file's credentials are used as usual.
        String rejectedKey = rejectedAccessKeyId.get();
        boolean diskTokenRejected = rejectedKey != null && rejectedKey.equals(tokenFromDisc.getAccessToken().accessKeyId());
        if (rejectedKey != null && !diskTokenRejected) {
            clearRejectedAccessKeyId(rejectedKey);
        }

        Duration effectivePrefetch = CacheRefreshUtils.computePrefetchWindow(currentExpirationTime, prefetchTime, Instant.now());
        if (!diskTokenRejected
            && shouldNotRefresh(currentExpirationTime, staleTime)
            && shouldNotRefresh(currentExpirationTime, effectivePrefetch)) {
            log.debug(() -> "Using access token from disk, current expiration time is : " + currentExpirationTime);
            AwsCredentials credentials = tokenFromDisc.getAccessToken()
                .toBuilder()
                .providerName(this.providerName)
                .build();

            return RefreshResult.builder(credentials)
                                .staleTime(currentExpirationTime.minus(staleTime))
                                .prefetchTime(currentExpirationTime.minus(effectivePrefetch))
                                .expiration(currentExpirationTime)
                                .build();
        }

        if (diskTokenRejected) {
            log.debug(() -> "The credentials in the token cache file were rejected by a service; refreshing them from the "
                            + "Signin service.");
        }
        // A failed refresh throws, and the rejection stays recorded, so the next refresh that CachedSupplier allows (after
        // its backoff) calls the Sign-In service again rather than returning the rejected credentials.
        RefreshResult<AwsCredentials> refreshed = refreshFromSigninService(tokenFromDisc);
        if (diskTokenRejected) {
            clearRejectedAccessKeyId(rejectedKey);
        }
        return refreshed;
    }

    /**
     * Clears the recorded rejection only if it is still {@code handledRejection} (compared by reference), so that a rejection
     * of a different key, recorded by {@link #invalidate(AwsCredentialsIdentity)} after {@code handledRejection} was read, is
     * not lost. A rejection that is left in place is harmless: the next refresh clears it without calling the Sign-In service
     * unless the token file still holds that key.
     */
    private void clearRejectedAccessKeyId(String handledRejection) {
        rejectedAccessKeyId.compareAndSet(handledRejection, null);
    }

    private RefreshResult<AwsCredentials> refreshFromSigninService(LoginAccessToken tokenFromDisc) {
        log.debug(() -> "Credentials are near expiration/expired, refreshing from Signin service.");

        // All client-side validation of the token happens before the Sign-In call, so that a failure is reported as
        // non-recoverable and no request is made. OnDiskTokenManager already rejects a token with a missing or empty account
        // ID; this check is defensive.
        String accountId = tokenFromDisc.getAccessToken().accountId().orElseThrow(
            () -> invalidToken("required member 'accessToken.accountId' not found", null));
        requireNotEmpty(accountId, "accessToken.accountId");
        DpopIdentity dpopIdentity = loadDpopIdentity(tokenFromDisc);

        try (SdkPlugin dpopAuthPlugin = DpopAuthPlugin.create(dpopIdentity)) {
            CreateOAuth2TokenRequest.Builder refreshRequestBuilder =
                CreateOAuth2TokenRequest
                    .builder()
                    .tokenInput(t -> t
                        .clientId(tokenFromDisc.getClientId())
                        .refreshToken(tokenFromDisc.getRefreshToken())
                        .grantType("refresh_token"));
            addRefreshPlugins(refreshRequestBuilder, dpopAuthPlugin, tokenFromDisc);

            CreateOAuth2TokenResponse createTokenResponse = signinClient.createOAuth2Token(refreshRequestBuilder.build());

            Instant newExpiration = Instant.now().plusSeconds(createTokenResponse.tokenOutput().expiresIn());
            AwsSessionCredentials updatedCredentials = AwsSessionCredentials
                .builder()
                .accessKeyId(createTokenResponse.tokenOutput().accessToken().accessKeyId())
                .secretAccessKey(createTokenResponse.tokenOutput().accessToken().secretAccessKey())
                .sessionToken(createTokenResponse.tokenOutput().accessToken().sessionToken())
                .accountId(accountId)
                .expirationTime(newExpiration)
                .providerName(this.providerName)
                .build();

            onDiskTokenManager.storeToken(tokenFromDisc.toBuilder()
                                                       .accessToken(updatedCredentials)
                                                       .refreshToken(createTokenResponse.tokenOutput().refreshToken())
                                                       .build());

            return RefreshResult.builder((AwsCredentials) updatedCredentials)
                                .staleTime(newExpiration.minus(staleTime))
                                .prefetchTime(newExpiration.minus(
                                    CacheRefreshUtils.computePrefetchWindow(newExpiration, prefetchTime, Instant.now())))
                                .expiration(newExpiration)
                                .build();
        } catch (AccessDeniedException accessDeniedException) {
            if (accessDeniedException.error() == null) {
                throw accessDeniedException;
            }

            switch (accessDeniedException.error()) {
                case TOKEN_EXPIRED:
                    throw SdkClientException.create(
                        "Your session has expired. Please reauthenticate.",
                        accessDeniedException);
                case USER_CREDENTIALS_CHANGED:
                    throw SdkClientException.create(
                        "Unable to refresh credentials because of a change in your password. "
                        + "Please reauthenticate with your new password.",
                        accessDeniedException
                    );
                case INSUFFICIENT_PERMISSIONS:
                    // Wrap with a helpful message, but still non-recoverable — the predicate checks the cause.
                    throw SdkClientException.create(
                        "Unable to refresh credentials due to insufficient permissions. You may be missing permission "
                        + "for the 'CreateOAuth2Token' action.",
                        accessDeniedException
                    );
                default:
                    throw accessDeniedException;

            }
        }
    }

    private DpopIdentity loadDpopIdentity(LoginAccessToken token) {
        // OnDiskTokenManager already rejects a token with a missing or empty dpopKey; this check is defensive.
        requireNotEmpty(token.getDpopKey(), "dpopKey");
        try {
            return DpopIdentity.create(token.getDpopKey());
        } catch (RuntimeException e) {
            throw invalidToken("member 'dpopKey' is not a valid EC private key", e);
        }
    }

    private static void addRefreshPlugins(CreateOAuth2TokenRequest.Builder builder,
                                          SdkPlugin dpopAuthPlugin,
                                          LoginAccessToken tokenFromDisc) {
        String signInRegion = tokenFromDisc.getSignInRegion();

        AwsRequestOverrideConfiguration.Builder overrideConfig = AwsRequestOverrideConfiguration
            .builder()
            .addPlugin(dpopAuthPlugin);
        if (!StringUtils.isBlank(signInRegion)) {
            log.debug(() -> "Sending refresh request to the token's signInRegion: " + signInRegion);
            overrideConfig.addPlugin(signInRegionPlugin(signInRegion));
        }
        builder.overrideConfiguration(overrideConfig.build());
    }

    /**
     * Create a per-request plugin that sets the region of the refresh request to the region where the session was created.
     */
    private static SdkPlugin signInRegionPlugin(String signInRegion) {
        Region region = Region.of(signInRegion.trim());
        return config -> {
            SigninServiceClientConfiguration.Builder scb =
                Validate.isInstanceOf(SigninServiceClientConfiguration.Builder.class, config,
                                      "signInRegion plugin must be applied to a SigninServiceClient");
            scb.region(region);
        };
    }

    /**
     * Rejects a required token member that is empty or whitespace-only, the same way {@link OnDiskTokenManager} does. A
     * {@code null} value is not checked here; the caller reports it.
     */
    private void requireNotEmpty(String value, String member) {
        if (value != null && StringUtils.isBlank(value)) {
            throw invalidToken("member '" + member + "' is empty", null);
        }
    }

    /**
     * Creates the exception for a cached token that cannot be used. The message never includes the token contents.
     */
    private InvalidLoginTokenException invalidToken(String problem, Throwable cause) {
        return InvalidLoginTokenException.create("Invalid token cache file for login_session `" + loginSession + "` in "
                                                 + tokenCacheLocation + ": " + problem + ". You must re-authenticate.",
                                                 cause);
    }

    /**
     * Determines whether a given exception represents a non-recoverable refresh failure that should bypass
     * static stability. For Login, this includes:
     * <ul>
     *   <li>The cached login token is missing or invalid (a required member is missing or malformed, or the dpopKey is
     *       invalid), detected before calling the Sign-In service (requires re-authentication). A failure to read a token
     *       file that exists is recoverable, because it may be transient.</li>
     *   <li>An {@link AccessDeniedException} with error code {@link OAuth2ErrorCode#TOKEN_EXPIRED},
     *       {@link OAuth2ErrorCode#USER_CREDENTIALS_CHANGED}, or {@link OAuth2ErrorCode#INSUFFICIENT_PERMISSIONS}</li>
     *   <li>A {@link ValidationException} returned by the Sign-In {@code CreateOAuth2Token} operation, with any error
     *       code</li>
     * </ul>
     * Each Sign-In exception is matched whether it is thrown directly or as the cause of the thrown exception.
     */
    private static boolean isNonRecoverableError(RuntimeException e) {
        if (e instanceof InvalidLoginTokenException) {
            return true;
        }

        // CreateOAuth2Token is the only Sign-In operation this provider calls, so any ValidationException is from it.
        if (exceptionOrCause(e, ValidationException.class) != null) {
            return true;
        }

        AccessDeniedException ade = exceptionOrCause(e, AccessDeniedException.class);
        if (ade == null) {
            return false;
        }
        return ade.error() == OAuth2ErrorCode.TOKEN_EXPIRED
               || ade.error() == OAuth2ErrorCode.USER_CREDENTIALS_CHANGED
               || ade.error() == OAuth2ErrorCode.INSUFFICIENT_PERMISSIONS;
    }

    /**
     * Returns {@code e} if it is an instance of {@code type}, else the cause of {@code e} if that is an instance of
     * {@code type}, else {@code null}.
     */
    private static <T extends Throwable> T exceptionOrCause(RuntimeException e, Class<T> type) {
        if (type.isInstance(e)) {
            return type.cast(e);
        }
        if (type.isInstance(e.getCause())) {
            return type.cast(e.getCause());
        }
        return null;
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
     * Get a builder for creating a custom {@link LoginCredentialsProvider}.
     */
    public static Builder builder() {
        return new BuilderImpl();
    }

    @Override
    public AwsCredentials resolveCredentials() {
        return credentialCache.get();
    }

    @Override
    public CompletableFuture<Void> invalidate(AwsCredentialsIdentity identity) {
        // Record the rejected key before invalidating the cache, so that the refresh that follows the invalidation sees it and
        // calls the Sign-In service instead of returning the same credentials from the token file. The key is recorded even if
        // CachedSupplier skips the invalidation, because the cached credentials have a different key or a refresh holds its
        // lock. That is harmless: the recorded key forces a Sign-In call only if the token file still holds it when a refresh
        // runs, and otherwise that refresh clears it. A refresh already in progress may have checked for a rejection before the
        // key was recorded and return the rejected credentials. CachedSupplier treats that refresh as failed if the rejection
        // is recorded before it checks the fetched credentials. Otherwise the next rejection invalidates the cache again.
        // Either way, the next refresh calls the Sign-In service.
        String rejectedKey = identity.accessKeyId();
        rejectedAccessKeyId.set(rejectedKey);
        credentialCache.invalidate(cachedCreds -> rejectedKey.equals(cachedCreds.accessKeyId()));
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
     * @return true if the token does NOT need to be refreshed - it is after the given refresh window, eg stale/prefetch time.
     */
    private static boolean shouldNotRefresh(Instant expiration, Duration refreshWindow) {
        Instant now = Instant.now();
        return expiration.isAfter(now.plus(refreshWindow));
    }

    /**
     * A builder for creating a custom {@link LoginCredentialsProvider}.
     */
    @NotThreadSafe
    public interface Builder extends CopyableBuilder<Builder, LoginCredentialsProvider> {
        /**
         * Configure the {@link SigninClient} to use when calling Signin to update the session. This client should not be shut
         * down as long as this credentials provider is in use.
         * <p>
         * When the cached login token records a {@code signInRegion}, refresh requests are sent to that region instead of the
         * client's configured region, unless the client has an explicit endpoint override.
         */
        Builder signinClient(SigninClient signinClient);

        /**
         * Configure whether the provider should fetch credentials asynchronously in the background. When enabled, a
         * dedicated thread performs credential refreshes during the advisory refresh window (defined by
         * {@link #prefetchTime(Duration)}), so that callers are less likely to block waiting for credentials. Additional
         * resources (a thread) are used to maintain the provider.
         *
         * <p>Regardless of this setting, callers will block if credentials enter the mandatory refresh window (defined by
         * {@link #staleTime(Duration)}).
         *
         * <p>By default, this is disabled.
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
         * <p>By default, this is 1 minute.
         *
         * @param staleTime the duration before expiration that triggers mandatory (blocking) refresh
         */
        Builder staleTime(Duration staleTime);

        /**
         * Configure the amount of time, relative to credential expiration, that defines the advisory refresh window. When
         * the cached credentials are within this window (i.e., their remaining lifetime is less than this duration), the
         * provider will attempt to refresh them proactively. If the refresh fails, the provider returns the existing cached
         * credentials without error and will not attempt another refresh until a backoff period has elapsed. If the failure is
         * non-recoverable (for example, a missing or invalid login token cache file, or an {@code AccessDeniedException} with
         * {@code TOKEN_EXPIRED}, which require re-authenticating), the error is raised immediately instead and no backoff is
         * applied.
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
         * successful refresh.
         *
         * @param prefetchTime the duration before expiration that triggers advisory (proactive) refresh
         */
        Builder prefetchTime(Duration prefetchTime);

        /**
         * The login session name used to retrieve the cached token.
         */
        Builder loginSession(String loginSession);

        /**
         * Configure the path to the token cache.  Defaults to the value of the AWS_LOGIN_CACHE_DIRECTORY
         * environment variable or if unset to HOME/.aws/login/cache.
         */
        Builder tokenCacheLocation(Path tokenCacheLocation);

        /**
         * An optional string denoting previous credentials providers that are chained with this one. This method is primarily
         * intended for use by AWS SDK internal components and should not be used directly by external users.
         */
        @SdkInternalApi
        Builder sourceChain(String sourceChain);

        /**
         * Create a {@link LoginCredentialsProvider} using the configuration applied to this builder.
         */
        @Override
        LoginCredentialsProvider build();
    }

    protected static final class BuilderImpl implements Builder {
        private Boolean asyncCredentialUpdateEnabled = false;
        private SigninClient signinClient;
        private Duration staleTime;
        private Duration prefetchTime;
        private String loginSession;
        private String sourceChain;
        private Path tokenCacheLocation;

        BuilderImpl() {

        }

        public BuilderImpl(LoginCredentialsProvider provider) {
            this.asyncCredentialUpdateEnabled = provider.asyncCredentialUpdateEnabled;
            this.signinClient = provider.signinClient;
            this.staleTime = provider.staleTime;
            this.prefetchTime = provider.prefetchTime;
            this.loginSession = provider.loginSession;
            this.sourceChain = provider.sourceChain;
        }

        @Override
        public Builder signinClient(SigninClient signinClient) {
            this.signinClient = signinClient;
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
        public Builder loginSession(String loginSession) {
            this.loginSession = loginSession;
            return this;
        }

        @Override
        public Builder sourceChain(String sourceChain) {
            this.sourceChain = sourceChain;
            return this;
        }

        @Override
        public Builder tokenCacheLocation(Path tokenCacheLocation) {
            this.tokenCacheLocation = tokenCacheLocation;
            return this;
        }

        @Override
        public LoginCredentialsProvider build() {
            return new LoginCredentialsProvider(this);
        }
    }
}
