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

package software.amazon.awssdk.http.crt;

import static software.amazon.awssdk.http.HttpMetric.HTTP_CLIENT_NAME;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.crt.http.HttpException;
import software.amazon.awssdk.crt.http.HttpStreamManager;
import software.amazon.awssdk.http.ExecutableHttpRequest;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.Protocol;
import software.amazon.awssdk.http.ResponseTimingHttpRequest;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.SdkHttpConfigurationOption;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.http.crt.internal.AwsCrtClientBuilderBase;
import software.amazon.awssdk.http.crt.internal.CrtRequestContext;
import software.amazon.awssdk.http.crt.internal.CrtRequestExecutor;
import software.amazon.awssdk.http.crt.internal.CrtUtils;
import software.amazon.awssdk.utils.AttributeMap;
import software.amazon.awssdk.utils.CompletableFutureUtils;
import software.amazon.awssdk.utils.Validate;

/**
 * An implementation of {@link SdkHttpClient} that uses the AWS Common Runtime (CRT) Http Client to communicate with
 * Http Web Services. This client has a synchronous interface, but uses non-blocking IO.
 *
 * <p>This can be created via {@link #builder()}</p>
 * {@snippet :
 * SdkHttpClient client = AwsCrtHttpClient.builder()
 *                                     .maxConcurrency(100)
 *                                     .connectionTimeout(Duration.ofSeconds(1))
 *                                     .connectionMaxIdleTime(Duration.ofSeconds(5))
 *                                     .build();
 *}
 *
 */
@SdkPublicApi
public final class AwsCrtHttpClient extends AwsCrtHttpClientBase implements SdkHttpClient {

    private AwsCrtHttpClient(DefaultBuilder builder, AttributeMap config) {
        super(builder, validateProtocol(config));
    }

    private static AttributeMap validateProtocol(AttributeMap config) {
        if (config.get(SdkHttpConfigurationOption.PROTOCOL) == Protocol.HTTP2) {
            throw new UnsupportedOperationException(
                "HTTP/2 is not supported for sync HTTP clients. Either use HTTP/1.1 (the default) or use an async "
                + "HTTP client (e.g., AwsCrtAsyncHttpClient).");
        }
        return config;
    }

    public static AwsCrtHttpClient.Builder builder() {
        return new DefaultBuilder();
    }

    /**
     * Create a {@link AwsCrtHttpClient} client with the default configuration
     *
     * @return an {@link SdkHttpClient}
     */
    public static SdkHttpClient create() {
        return new DefaultBuilder().build();
    }

    @Override
    public String clientName() {
        return super.clientName();
    }

    @Override
    public ExecutableHttpRequest prepareRequest(HttpExecuteRequest request) {
        request.metricCollector()
               .ifPresent(metricCollector -> metricCollector.reportMetric(HTTP_CLIENT_NAME, clientName()));

        HttpStreamManager streamManager = getOrCreateConnectionPool(poolKey(request.httpRequest()));
        CrtRequestContext context = CrtRequestContext.builder()
                                                     .streamManager(streamManager)
                                                     .readBufferSize(this.readBufferSize)
                                                     .request(request)
                                                     .build();
        return new CrtHttpRequest(context);
    }

    private static final class CrtHttpRequest implements ResponseTimingHttpRequest {
        private final CrtRequestContext context;
        private Runnable responseHeadersReceivedCallback = () -> { };
        private volatile CompletableFuture<SdkHttpFullResponse> responseFuture;

        private CrtHttpRequest(CrtRequestContext context) {
            this.context = context;
        }

        @Override
        public void responseHeadersReceivedCallback(Runnable callback) {
            this.responseHeadersReceivedCallback = Validate.paramNotNull(callback, "callback");
        }

        @Override
        public HttpExecuteResponse call() throws IOException {
            HttpExecuteResponse.Builder builder = HttpExecuteResponse.builder();

            try {
                responseFuture = new CrtRequestExecutor().execute(context, responseHeadersReceivedCallback);
                SdkHttpFullResponse response = CompletableFutureUtils.joinInterruptibly(responseFuture);
                builder.response(response);
                builder.responseBody(response.content().orElse(null));
                return builder.build();
            } catch (CompletionException e) {
                Throwable cause = e.getCause();

                // Complete the future exceptionally to trigger connection cleanup in the response handler.
                // Handles thread-interrupt case where joinInterruptibly throws due to
                // InterruptedException. Without this, the
                // Ensures that closeConnection() is invoked to prevent leaking the connection from the pool.
                if (responseFuture != null) {
                    responseFuture.completeExceptionally(cause != null ? cause : e);
                }

                if (cause instanceof IOException) {
                    throw (IOException) cause;
                }

                if (cause instanceof HttpException) {
                    throw (HttpException) cause;
                }

                if (CrtUtils.isMaxPendingAcquisitionsExceeded(cause)) {
                    throw (IllegalStateException) cause;
                }

                if (cause instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Request was cancelled", cause);
                }
                throw new RuntimeException(e.getCause());
            }
        }

        @Override
        public void abort() {
            if (responseFuture != null) {
                responseFuture.completeExceptionally(new IOException("Request was cancelled"));
            }
        }
    }

    /**
     * Builder that allows configuration of the AWS CRT HTTP implementation.
     */
    public interface Builder extends SdkHttpClient.Builder<AwsCrtHttpClient.Builder> {

        /**
         * The Maximum number of allowed concurrent requests. For HTTP/1.1 this is the same as max connections.
         * @param maxConcurrency maximum concurrency per endpoint
         * @return The builder of the method chaining.
         */
        AwsCrtHttpClient.Builder maxConcurrency(Integer maxConcurrency);

        /**
         * Configure the maximum number of requests to an endpoint that can wait for a connection once
         * {@link #maxConcurrency(Integer)} connections are in use. When the limit is reached, a new request fails
         * immediately instead of waiting.
         *
         * <p>
         * By default (when this is not set), the number of waiting requests is not limited; how long each request may wait is
         * controlled by {@link #connectionAcquisitionTimeout(Duration)}.
         *
         * @param maxPendingConnectionAcquires the maximum number of waiting requests per endpoint; must be positive, or
         *                                     {@code null} to remove the limit (the default)
         * @return The builder of the method chaining.
         */
        AwsCrtHttpClient.Builder maxPendingConnectionAcquires(Integer maxPendingConnectionAcquires);

        /**
         * Configures the number of unread bytes that can be buffered in the
         * client before we stop reading from the underlying TCP socket and wait for the Subscriber
         * to read more data.
         *
         * @param readBufferSize The number of bytes that can be buffered.
         * @return The builder of the method chaining.
         */
        AwsCrtHttpClient.Builder readBufferSizeInBytes(Long readBufferSize);

        /**
         * Configure the number of event-loop (IO) threads in this client's event-loop group.
         *
         * <p>By default (when this is not set), the client shares a single, process-wide event-loop group sized to
         * {@code Runtime.getRuntime().availableProcessors()}, shared with every other CRT client in the JVM. When this value is
         * set, the client instead creates and owns a private event-loop group of the given size; that group is shut down when
         * this client is closed and is not shared with any other client.
         *
         * <p>This is an advanced tuning and isolation control, and each client configured with an explicit size consumes that
         * many additional IO threads. Oversizing wastes threads and adds context-switching and memory overhead without improving
         * throughput; undersizing can leave the client's IO as a bottleneck and underutilize available cores. The best value
         * depends on your workload and hardware, so benchmark your own application before changing it from the default. An
         * excessively high value relative to the number of available processors is logged as a warning.
         *
         * @param numEventLoopThreads the number of event-loop threads; must be greater than 1, or {@code null} to use the shared
         *                           default.
         * @return The builder for method chaining.
         */
        AwsCrtHttpClient.Builder numEventLoopThreads(Integer numEventLoopThreads);

        /**
         * Sets the http proxy configuration to use for this client.
         * @param proxyConfiguration The http proxy configuration to use
         * @return The builder of the method chaining.
         */
        AwsCrtHttpClient.Builder proxyConfiguration(ProxyConfiguration proxyConfiguration);

        /**
         * Sets the http proxy configuration to use for this client.
         *
         * @param proxyConfigurationBuilderConsumer The consumer of the proxy configuration builder object.
         * @return the builder for method chaining.
         */
        AwsCrtHttpClient.Builder proxyConfiguration(Consumer<ProxyConfiguration.Builder> proxyConfigurationBuilderConsumer);

        /**
         * Configure the health checks for all connections established by this client. This is the CRT client's knob for a
         * read/write inactivity timeout: a connection whose throughput stays below
         * {@link ConnectionHealthConfiguration#minimumThroughputInBps()} for
         * {@link ConnectionHealthConfiguration#minimumThroughputTimeout()} is considered unhealthy and shut down, failing the
         * in-flight request with a retryable {@code IOException}.
         *
         * <p>To set a read/write inactivity timeout, use {@code minimumThroughputInBps(1L)} with
         * {@code minimumThroughputTimeout(yourDuration)}: any byte moved in either direction resets the window, so the connection
         * is shut down only after {@code yourDuration} elapses with no bytes transferred. The timeout has whole-second
         * granularity and must be at least two seconds.
         *
         * <p>When this client is created and managed by an AWS SDK service client, a default read/write inactivity timeout
         * may be applied automatically, resolved per service by the SDK. When this client is built directly and supplied to a
         * service client, or used standalone, no automatic default is applied; monitoring is enabled only by an explicit
         * configuration set here, which always takes precedence over any SDK-applied default.
         *
         * @param healthChecksConfiguration The health checks config to use
         * @return The builder of the method chaining.
         */
        AwsCrtHttpClient.Builder connectionHealthConfiguration(ConnectionHealthConfiguration healthChecksConfiguration);

        /**
         * A convenience method that creates an instance of the {@link ConnectionHealthConfiguration} builder, avoiding the
         * need to create one manually via {@link ConnectionHealthConfiguration#builder()}.
         *
         * @param healthChecksConfigurationBuilder The health checks config builder to use
         * @return The builder of the method chaining.
         * @see #connectionHealthConfiguration(ConnectionHealthConfiguration)
         */
        AwsCrtHttpClient.Builder connectionHealthConfiguration(Consumer<ConnectionHealthConfiguration.Builder>
                                                                        healthChecksConfigurationBuilder);

        /**
         * Configure the maximum amount of time that a connection should be allowed to remain open while idle.
         * @param connectionMaxIdleTime the maximum amount of connection idle time
         * @return The builder of the method chaining.
         */
        AwsCrtHttpClient.Builder connectionMaxIdleTime(Duration connectionMaxIdleTime);

        /**
         * The amount of time to wait when initially establishing a connection before giving up and timing out.
         * @param connectionTimeout timeout
         * @return The builder of the method chaining.
         */
        AwsCrtHttpClient.Builder connectionTimeout(Duration connectionTimeout);

        /**
         * The amount of time to wait when acquiring a connection from the pool before giving up and timing out.
         * @param connectionAcquisitionTimeout the timeout duration
         * @return this builder for method chaining.
         */
        AwsCrtHttpClient.Builder connectionAcquisitionTimeout(Duration connectionAcquisitionTimeout);

        /**
         * Configure the maximum amount of time that a TLS handshake is allowed to take from the time the CLIENT HELLO
         * message is sent to the time the client and server have fully negotiated ciphers and exchanged keys.
         *
         * <p>By default, it's 10 seconds.
         *
         * @param tlsNegotiationTimeout the timeout duration; must be positive
         * @return this builder for method chaining.
         */
        AwsCrtHttpClient.Builder tlsNegotiationTimeout(Duration tlsNegotiationTimeout);

        /**
         * Configure whether to enable {@code tcpKeepAlive} and relevant configuration for all connections established by this
         * client.
         *
         * <p>
         * By default, tcpKeepAlive is disabled. You can enable {@code tcpKeepAlive} by providing this configuration
         * and specifying periodic TCP keepalive packet intervals and timeouts. This may be required for certain connections for
         * longer durations than default socket timeouts.
         *
         * @param tcpKeepAliveConfiguration The TCP keep-alive configuration to use
         * @return The builder of the method chaining.
         */
        AwsCrtHttpClient.Builder tcpKeepAliveConfiguration(TcpKeepAliveConfiguration tcpKeepAliveConfiguration);

        /**
         * Configure whether to enable {@code tcpKeepAlive} and relevant configuration for all connections established by this
         * client.
         *
         * <p>
         * A convenience method that creates an instance of the {@link TcpKeepAliveConfiguration} builder, avoiding the
         * need to create one manually via {@link TcpKeepAliveConfiguration#builder()}.
         *
         * @param tcpKeepAliveConfigurationBuilder The TCP keep-alive configuration builder to use
         * @return The builder of the method chaining.
         * @see #tcpKeepAliveConfiguration(TcpKeepAliveConfiguration)
         */
        AwsCrtHttpClient.Builder tcpKeepAliveConfiguration(Consumer<TcpKeepAliveConfiguration.Builder>
                                                                    tcpKeepAliveConfigurationBuilder);

        /**
         * Configure whether to enable a hybrid post-quantum key exchange option for the Transport Layer Security (TLS)
         * network encryption protocol when communicating with services that support Post Quantum TLS. If Post Quantum
         * cipher suites are not supported on the platform, the SDK will use the default TLS cipher suites.
         *
         * <p>
         * See <a href="https://docs.aws.amazon.com/kms/latest/developerguide/pqtls.html">Using hybrid post-quantum
         * TLS with AWS KMS</a>
         *
         * <p>
         * It's enabled by default. If set to {@code false}, the SDK will use the latest recommended non-post-quantum
         * TLS cipher policy, which may change over time as the underlying CRT library is updated.
         *
         * @param postQuantumTlsEnabled whether to prefer Post Quantum TLS
         * @return The builder of the method chaining.
         */
        AwsCrtHttpClient.Builder postQuantumTlsEnabled(Boolean postQuantumTlsEnabled);

        /**
         * Configure the minimum TLS protocol version the client will accept when negotiating
         * a TLS connection. Handshakes that would negotiate a lower version will fail.
         *
         * <p>If not set, the platform + CRT default is used (equivalent to
         * {@link TlsVersion#SYSTEM_DEFAULT}).
         *
         * <p>This option is mutually exclusive with {@link #postQuantumTlsEnabled(Boolean)
         * postQuantumTlsEnabled(false)}. Attempting to set both will cause client construction
         * to fail with an {@link IllegalStateException}.
         *
         * <p><b>macOS:</b> the default CRT TLS backend on macOS (Apple Secure Transport) does not
         * support TLS 1.3. To use {@link TlsVersion#TLS_1_3} on macOS you must set the environment
         * variable {@code AWS_CRT_USE_NON_FIPS_TLS_13} to any non-empty value at process startup so
         * the CRT selects its s2n-tls backend. See {@link TlsVersion} for details.
         *
         * @param minTlsVersion the minimum acceptable TLS version; {@code null} clears
         *                      the value and reverts to the platform default
         * @return this builder for method chaining
         */
        AwsCrtHttpClient.Builder minTlsVersion(TlsVersion minTlsVersion);

        /**
         * Configure whether the client trusts the certificate authorities in the trust store specified by the JSSE system
         * properties {@code javax.net.ssl.trustStore}, {@code javax.net.ssl.trustStorePassword},
         * {@code javax.net.ssl.trustStoreType} and {@code javax.net.ssl.trustStoreProvider}, instead of the OS trust store.
         *
         * <p>
         * It's disabled by default, and the client trusts the OS trust store even when these properties are set. When enabled,
         * the properties are read once, when the client is built. If {@code javax.net.ssl.trustStore} is not set, the client
         * trusts the OS trust store. The trust store also applies to the TLS connection to an HTTPS proxy. The trust store is not
         * read when {@link SdkHttpConfigurationOption#TRUST_ALL_CERTIFICATES} is enabled.
         *
         * <p>
         * Unlike the Apache, Netty, and URL connection HTTP clients, which use the JDK's TLS implementation, building the client
         * fails with an {@link IllegalStateException} if the trust store cannot be loaded (for example, the file does not exist,
         * the password is wrong, or the store contains no certificates or more than 1024 certificates) or if
         * {@code javax.net.ssl.trustStore} is {@code NONE}, instead of falling back to a default trust store. Certificates are
         * validated by the native TLS implementation, so JDK validation settings such as
         * {@code jdk.certpath.disabledAlgorithms} do not apply.
         *
         * @param useTrustStoreSystemProperties whether to use the trust store specified by the JSSE system properties;
         *                                      {@code null} reverts to the default ({@code false})
         * @return The builder of the method chaining.
         */
        AwsCrtHttpClient.Builder useTrustStoreSystemProperties(Boolean useTrustStoreSystemProperties);
    }

    /**
     * Factory that allows more advanced configuration of the AWS CRT HTTP implementation.
     * Use {@link #builder()} to configure and construct an immutable instance of the factory.
     */
    private static final class DefaultBuilder
        extends AwsCrtClientBuilderBase<AwsCrtHttpClient.Builder> implements AwsCrtHttpClient.Builder {


        @Override
        public AwsCrtHttpClient build() {
            return new AwsCrtHttpClient(this, getAttributeMap().build()
                                                         .merge(AwsCrtHttpClientBase.AWS_CRT_HTTP_DEFAULTS)
                                                         .merge(SdkHttpConfigurationOption.GLOBAL_HTTP_DEFAULTS));
        }

        @Override
        public AwsCrtHttpClient buildWithDefaults(AttributeMap serviceDefaults) {
            return new AwsCrtHttpClient(this, getAttributeMap().build()
                                                         .merge(serviceDefaults)
                                                         .merge(AwsCrtHttpClientBase.AWS_CRT_HTTP_DEFAULTS)
                                                         .merge(SdkHttpConfigurationOption.GLOBAL_HTTP_DEFAULTS));
        }
    }

}
