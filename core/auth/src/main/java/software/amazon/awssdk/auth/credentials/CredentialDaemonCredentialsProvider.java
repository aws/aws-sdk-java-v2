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

package software.amazon.awssdk.auth.credentials;

import static software.amazon.awssdk.utils.cache.CachedSupplier.StaleValueBehavior.ALLOW;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.annotations.SdkTestInternalApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.auth.credentials.internal.daemon.CredentialDaemonClient;
import software.amazon.awssdk.auth.credentials.internal.daemon.CredentialDaemonRequest;
import software.amazon.awssdk.auth.credentials.internal.daemon.CredentialDaemonResponse;
import software.amazon.awssdk.auth.credentials.internal.daemon.CredentialDaemonUtils;
import software.amazon.awssdk.core.useragent.BusinessMetricFeatureId;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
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
 * Loads short-lived credentials from a local credential daemon over a Unix domain socket. This is used to support the
 * {@code credential_daemon} profile setting.
 *
 * <p>
 * Each fetch opens a new connection to the daemon and sends one JSON-RPC 2.0 {@code credential/get} request. The socket is
 * looked up again on every fetch, in this order:
 * <ol>
 *     <li>The {@link Builder#socketPath(Path)} setting, when it is an absolute path.</li>
 *     <li>The {@code aws.credentialDaemonSocket} system property, when it holds an absolute path.</li>
 *     <li>The {@code AWS_CREDENTIAL_DAEMON_SOCKET} environment variable, when it holds an absolute path.</li>
 *     <li>{@code $HOME/.aws/credential-daemon.sock}, when anything is there: a socket, a symbolic link, or a link whose
 *     target is missing. {@code HOME} is read from the environment, and this location is skipped when {@code HOME} is
 *     unset, empty or relative.</li>
 * </ol>
 * The first location that applies is dialed, and no other location is tried if that dial fails. When no location applies,
 * or when the link's target is missing, the provider raises {@link CredentialDaemonException#NOT_RUNNING} without dialing.
 *
 * <p>
 * The daemon must accept the connection within the connect timeout (default 1 second), and the whole call must finish within
 * the call timeout (default 5 seconds).
 *
 * <p>
 * The daemon is reached over a Unix domain socket, so this provider needs Linux or macOS. On Java 16 or later, it uses the
 * Java runtime's Unix domain socket channels. On Java 8 to 15, it needs the
 * <a href="https://kohlschutter.github.io/junixsocket/">junixsocket</a> library on the class path, which the SDK finds at run
 * time:
 * <pre>{@code
 * <dependency>
 *     <groupId>com.kohlschutter.junixsocket</groupId>
 *     <artifactId>junixsocket-core</artifactId>
 *     <version>${junixsocket.version}</version>
 *     <type>pom</type>
 * </dependency>
 * }</pre>
 * On Java 16 or later, the provider uses the Java runtime even when junixsocket is present. On Java 8 to 15 without
 * junixsocket, on Android and on other operating systems such as Windows, every call fails with
 * {@link CredentialDaemonException#UNSUPPORTED_PLATFORM}.
 *
 * <p>
 * Without junixsocket, an application can still use the daemon's credentials through the AWS CLI. Give it a separate profile
 * that does not set {@code credential_daemon} and runs the CLI as a credential process, for example:
 * <pre>
 * [profile daemon-via-cli]
 * credential_process = aws configure export-credentials --profile my-daemon-profile --format process
 * </pre>
 * where {@code my-daemon-profile} is the profile that sets {@code credential_daemon}.
 *
 * <p>
 * The provider caches the credentials and refreshes them before they expire, as the other credential providers do. If a
 * refresh fails with a recoverable error, such as {@link CredentialDaemonException#NOT_RUNNING}, the provider keeps
 * returning the cached credentials, even after they expire, and tries again after a backoff. The errors that need the
 * customer to act ({@link CredentialDaemonException#REAUTH_REQUIRED}, {@link CredentialDaemonException#CREDENTIAL_NOT_FOUND},
 * {@link CredentialDaemonException#UNSUPPORTED_MATERIAL}, {@link CredentialDaemonException#INVALID_CONFIG} and
 * {@link CredentialDaemonException#UNSUPPORTED_PLATFORM}) are raised at once, and are cached for 1 to 5 seconds. After a
 * service rejects the credentials ({@link #invalidate(AwsCredentialsIdentity)}), the next refresh calls the daemon. If the
 * daemon returns the same access key ID, that refresh counts as failed: the provider returns the cached credentials and
 * calls the daemon again after the backoff.
 *
 * <p>
 * Failures are raised as {@link CredentialDaemonException}, whose {@link CredentialDaemonException#errorCode()} identifies
 * the failure. If the calling thread is interrupted during the call to the daemon, the thread's interrupt status stays set.
 * When no credentials are cached, the provider raises {@link software.amazon.awssdk.core.exception.AbortedException}; when
 * credentials are cached, the interrupt counts as a recoverable refresh failure and the cached credentials are returned.
 *
 * <p>
 * This class can be created with {@link #builder()}.
 */
@SdkPublicApi
@ThreadSafe
public final class CredentialDaemonCredentialsProvider
    implements AwsCredentialsProvider,
               SdkAutoCloseable,
               ToCopyableBuilder<CredentialDaemonCredentialsProvider.Builder, CredentialDaemonCredentialsProvider> {
    private static final String CLASS_NAME = "CredentialDaemonCredentialsProvider";
    private static final String PROVIDER_NAME = BusinessMetricFeatureId.CREDENTIAL_DAEMON.value();
    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration DEFAULT_CALL_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration DEFAULT_STALE_TIME = Duration.ofMinutes(1);
    private static final Set<String> NON_RECOVERABLE_ERROR_CODES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        CredentialDaemonException.REAUTH_REQUIRED,
        CredentialDaemonException.CREDENTIAL_NOT_FOUND,
        CredentialDaemonException.UNSUPPORTED_MATERIAL,
        CredentialDaemonException.INVALID_CONFIG,
        CredentialDaemonException.UNSUPPORTED_PLATFORM)));

    private final String credentialName;
    private final String accountId;
    private final String roleName;
    private final Path socketPath;
    private final Duration connectTimeout;
    private final Duration callTimeout;
    private final Duration staleTime;
    private final Duration prefetchTime;
    private final Boolean asyncCredentialUpdateEnabled;
    private final String sourceChain;
    private final CredentialDaemonRequest request;
    private final CredentialDaemonClient client;
    private final CachedSupplier<AwsCredentials> credentialCache;

    private final Clock clock;

    private CredentialDaemonCredentialsProvider(BuilderImpl builder) {
        this.credentialName = builder.credentialName;
        if (!CredentialDaemonUtils.isValidCredentialName(credentialName)) {
            throw CredentialDaemonUtils.error(CredentialDaemonException.INVALID_CONFIG,
                                               "The credential name is not valid. It must be 1 to 64 characters from A-Z, "
                                               + "a-z, 0-9, '.', '_' and '-', and must not start with '.'.",
                                               null);
        }
        this.accountId = builder.accountId;
        this.roleName = builder.roleName;
        Validate.isTrue((accountId == null) == (roleName == null), "accountId and roleName must be set together.");
        this.socketPath = builder.socketPath;
        this.connectTimeout = Validate.isPositive(builder.connectTimeout, "connectTimeout");
        this.callTimeout = Validate.isPositive(builder.callTimeout, "callTimeout");
        this.staleTime = Optional.ofNullable(builder.staleTime).orElse(DEFAULT_STALE_TIME);
        Validate.isTrue(!staleTime.isNegative(), "staleTime (%s) must not be negative.", staleTime);
        this.prefetchTime = builder.prefetchTime;
        if (prefetchTime != null) {
            Validate.isTrue(staleTime.compareTo(prefetchTime) <= 0,
                            "staleTime (%s) must be less than or equal to prefetchTime (%s).", staleTime, prefetchTime);
        }
        this.asyncCredentialUpdateEnabled = builder.asyncCredentialUpdateEnabled;
        this.sourceChain = builder.sourceChain;
        String providerName = StringUtils.isEmpty(sourceChain) ? PROVIDER_NAME : sourceChain + "," + PROVIDER_NAME;
        this.request = new CredentialDaemonRequest(credentialName, accountId, roleName);
        this.client = CredentialDaemonClient.create(socketPath, connectTimeout, callTimeout, providerName);
        this.clock = builder.clock;

        CachedSupplier.Builder<AwsCredentials> cacheBuilder =
            CachedSupplier.builder(this::refresh)
                          .cachedValueName(toString())
                          .clock(clock)
                          .staleValueBehavior(ALLOW)
                          .prefetchJitterEnabled(false)
                          .nonRecoverableErrorPredicate(CredentialDaemonCredentialsProvider::isNonRecoverableError);
        if (Boolean.TRUE.equals(asyncCredentialUpdateEnabled)) {
            cacheBuilder.prefetchStrategy(new NonBlocking("sdk-credential-daemon-provider"));
        }
        this.credentialCache = cacheBuilder.build();
    }

    /**
     * Returns a new builder for a {@link CredentialDaemonCredentialsProvider}.
     */
    public static Builder builder() {
        return new BuilderImpl();
    }

    @Override
    public AwsCredentials resolveCredentials() {
        return credentialCache.get();
    }

    /**
     * Marks the given credentials as rejected by a service. If they are the cached credentials, the next call to
     * {@link #resolveCredentials()} calls the daemon instead of returning them. If the daemon returns the same access key ID,
     * the provider returns the cached credentials and calls the daemon again after the refresh backoff.
     */
    @Override
    public CompletableFuture<Void> invalidate(AwsCredentialsIdentity identity) {
        String rejectedAccessKeyId = identity.accessKeyId();
        credentialCache.invalidate(cachedCreds -> rejectedAccessKeyId.equals(cachedCreds.accessKeyId()));
        return CompletableFuture.completedFuture(null);
    }

    private RefreshResult<AwsCredentials> refresh() {
        CredentialDaemonResponse fetched = client.fetch(request);
        Instant expiresAt = fetched.expiresAt();
        Duration advisoryWindow = CacheRefreshUtils.computePrefetchWindow(expiresAt, prefetchTime, clock.instant());
        return RefreshResult.builder(fetched.credentials())
                            .staleTime(expiresAt.minus(staleTime))
                            .prefetchTime(expiresAt.minus(advisoryWindow))
                            .expiration(expiresAt)
                            .build();
    }

    private static boolean isNonRecoverableError(RuntimeException e) {
        return e instanceof CredentialDaemonException
               && NON_RECOVERABLE_ERROR_CODES.contains(((CredentialDaemonException) e).errorCode());
    }

    @Override
    public void close() {
        credentialCache.close();
    }

    @Override
    public Builder toBuilder() {
        return new BuilderImpl(this);
    }

    @Override
    public String toString() {
        return ToString.builder(CLASS_NAME)
                       .add("credential", credentialName)
                       .build();
    }

    /**
     * A builder for a {@link CredentialDaemonCredentialsProvider}.
     */
    public interface Builder extends CopyableBuilder<Builder, CredentialDaemonCredentialsProvider> {
        /**
         * Sets the name of the credential to request from the daemon. It must be 1 to 64 characters from
         * {@code A-Z a-z 0-9 . _ -}, and must not start with {@code .}. This setting is required.
         */
        Builder credentialName(String credentialName);

        /**
         * Sets the account ID to request credentials for. It must be set together with {@link #roleName(String)}.
         */
        Builder accountId(String accountId);

        /**
         * Sets the role name to request credentials for. It must be set together with {@link #accountId(String)}.
         */
        Builder roleName(String roleName);

        /**
         * Sets the path of the daemon's socket. When this is an absolute path, it is dialed instead of the
         * {@code aws.credentialDaemonSocket} system property, the {@code AWS_CREDENTIAL_DAEMON_SOCKET} environment variable
         * and {@code $HOME/.aws/credential-daemon.sock}, and no other location is tried if that dial fails. A relative path
         * counts as unset.
         *
         * <p>
         * Default: not set.
         */
        Builder socketPath(Path socketPath);

        /**
         * Sets how long to wait for the daemon to accept the connection.
         *
         * <p>
         * Default: 1 second.
         */
        Builder connectTimeout(Duration connectTimeout);

        /**
         * Sets how long the whole call to the daemon may take, from connecting to reading the response.
         *
         * <p>
         * Default: 5 seconds.
         */
        Builder callTimeout(Duration callTimeout);

        /**
         * Sets whether the provider fetches credentials in the background during the advisory refresh window (see
         * {@link #prefetchTime(Duration)}). If this is true, threads are less likely to block when credentials are loaded,
         * but a thread is used to maintain the provider. Callers still block once the credentials enter the mandatory
         * refresh window (see {@link #staleTime(Duration)}).
         *
         * <p>
         * Default: false.
         */
        Builder asyncCredentialUpdateEnabled(Boolean asyncCredentialUpdateEnabled);

        /**
         * Sets the mandatory refresh window: how long before the credentials expire the provider blocks callers until a
         * refresh attempt completes. If that attempt fails with a recoverable error, the provider returns the cached
         * credentials and tries again after a backoff. It must be less than or equal to {@link #prefetchTime(Duration)}.
         *
         * <p>
         * Default: 1 minute.
         */
        Builder staleTime(Duration staleTime);

        /**
         * Sets the advisory refresh window: how long before the credentials expire the provider starts refreshing them. If
         * that refresh fails with a recoverable error, the provider returns the cached credentials and tries again after a
         * backoff. It must be greater than or equal to {@link #staleTime(Duration)}.
         *
         * <p>
         * Default: computed from the credentials' remaining lifetime on each refresh: 5 minutes for 20 minutes or less,
         * 15 minutes for less than 90 minutes, and 60 minutes for 90 minutes or more.
         */
        Builder prefetchTime(Duration prefetchTime);

        /**
         * Sets an optional string denoting previous credentials providers that are chained with this one.
         *
         * <p>
         * <b>Note:</b> This method is primarily intended for use by AWS SDK internal components and should not be used
         * directly by external users.
         */
        Builder sourceChain(String sourceChain);

        /**
         * Builds the provider.
         *
         * @throws CredentialDaemonException with {@link CredentialDaemonException#INVALID_CONFIG} if the credential name
         * is not valid.
         */
        @Override
        CredentialDaemonCredentialsProvider build();
    }

    @SdkTestInternalApi
    static final class BuilderImpl implements Builder {
        private String credentialName;
        private String accountId;
        private String roleName;
        private Path socketPath;
        private Duration connectTimeout = DEFAULT_CONNECT_TIMEOUT;
        private Duration callTimeout = DEFAULT_CALL_TIMEOUT;
        private Duration staleTime;
        private Duration prefetchTime;
        private Boolean asyncCredentialUpdateEnabled = false;
        private String sourceChain;
        private Clock clock = Clock.systemUTC();

        private BuilderImpl() {
        }

        private BuilderImpl(CredentialDaemonCredentialsProvider provider) {
            this.credentialName = provider.credentialName;
            this.accountId = provider.accountId;
            this.roleName = provider.roleName;
            this.socketPath = provider.socketPath;
            this.connectTimeout = provider.connectTimeout;
            this.callTimeout = provider.callTimeout;
            this.staleTime = provider.staleTime;
            this.prefetchTime = provider.prefetchTime;
            this.asyncCredentialUpdateEnabled = provider.asyncCredentialUpdateEnabled;
            this.sourceChain = provider.sourceChain;
            this.clock = provider.clock;
        }

        Builder clock(Clock clock) {
            this.clock = clock;
            return this;
        }

        @Override
        public Builder credentialName(String credentialName) {
            this.credentialName = credentialName;
            return this;
        }

        @Override
        public Builder accountId(String accountId) {
            this.accountId = accountId;
            return this;
        }

        @Override
        public Builder roleName(String roleName) {
            this.roleName = roleName;
            return this;
        }

        @Override
        public Builder socketPath(Path socketPath) {
            this.socketPath = socketPath;
            return this;
        }

        @Override
        public Builder connectTimeout(Duration connectTimeout) {
            this.connectTimeout = connectTimeout;
            return this;
        }

        @Override
        public Builder callTimeout(Duration callTimeout) {
            this.callTimeout = callTimeout;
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
        public Builder sourceChain(String sourceChain) {
            this.sourceChain = sourceChain;
            return this;
        }

        @Override
        public CredentialDaemonCredentialsProvider build() {
            return new CredentialDaemonCredentialsProvider(this);
        }
    }
}
