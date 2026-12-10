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

package software.amazon.awssdk.http.nio.netty;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.http.ProxyAuthScheme;
import software.amazon.awssdk.http.nio.netty.internal.utils.NettyClientLogger;
import software.amazon.awssdk.utils.ProxyConfigProvider;
import software.amazon.awssdk.utils.ProxyEnvironmentSetting;
import software.amazon.awssdk.utils.ProxySystemSetting;
import software.amazon.awssdk.utils.StringUtils;
import software.amazon.awssdk.utils.builder.CopyableBuilder;
import software.amazon.awssdk.utils.builder.ToCopyableBuilder;

/**
 * Proxy configuration for {@link NettyNioAsyncHttpClient}. This class is used to configure an HTTP or HTTPS proxy to be used by
 * the {@link NettyNioAsyncHttpClient}.
 *
 * @see NettyNioAsyncHttpClient.Builder#proxyConfiguration(ProxyConfiguration)
 */
@SdkPublicApi
public final class ProxyConfiguration implements ToCopyableBuilder<ProxyConfiguration.Builder, ProxyConfiguration> {
    private static final NettyClientLogger log = NettyClientLogger.getLogger(ProxyConfiguration.class);

    private final Boolean useSystemPropertyValues;
    private final Boolean useEnvironmentVariablesValues;
    private final String scheme;
    private final String host;
    private final int port;
    private final String username;
    private final String password;
    private final ProxyAuthScheme proxyAuthScheme;
    private final Set<String> nonProxyHosts;

    private ProxyConfiguration(BuilderImpl builder) {
        this.useSystemPropertyValues = builder.useSystemPropertyValues;
        this.useEnvironmentVariablesValues = builder.useEnvironmentVariablesValues;
        this.scheme = builder.scheme;

        ProxyConfigProvider proxyConfigProvider =
            ProxyConfigProvider.fromSystemEnvironmentSettings(builder.useSystemPropertyValues,
                                                              builder.useEnvironmentVariablesValues,
                                                              builder.scheme);
        this.host = resolveHost(builder, proxyConfigProvider);
        this.port = resolvePort(builder, proxyConfigProvider);
        this.username = resolveUserName(builder, proxyConfigProvider);
        this.password = resolvePassword(builder, proxyConfigProvider);
        this.proxyAuthScheme = builder.proxyAuthScheme;
        this.nonProxyHosts = resolveNonProxyHosts(builder, proxyConfigProvider);
        validateProxyAuthConfig(proxyAuthScheme, username, password);
        warnOnIgnoredCredentials(builder);
    }

    private static void validateProxyAuthConfig(ProxyAuthScheme proxyAuthScheme, String username, String password) {
        if (proxyAuthScheme == ProxyAuthScheme.BASIC
            && (StringUtils.isEmpty(username) || StringUtils.isEmpty(password))) {
            throw new IllegalArgumentException("username and password must be configured when using BASIC proxy auth");
        }
    }

    /**
     * NEGOTIATE reads its credentials from the Kerberos ticket cache, so a username and password are dead configuration. Warn
     * rather than fail, and only when they were set directly on this builder: values resolved from system properties or
     * environment variables may not be under the caller's control, and warning about those would be noise.
     */
    private static void warnOnIgnoredCredentials(BuilderImpl builder) {
        if (builder.proxyAuthScheme == ProxyAuthScheme.NEGOTIATE
            && (builder.username != null || builder.password != null)) {
            log.warn(null, () -> "A proxy username and/or password was configured alongside the "
                                 + ProxyAuthScheme.NEGOTIATE + " proxy auth scheme, and will be ignored. " +
                                 ProxyAuthScheme.NEGOTIATE + " authenticates using the Kerberos ticket cache. Configure "
                                 + ProxyAuthScheme.BASIC + " to authenticate with a username and password instead.");
        }
    }

    private static Set<String> resolveNonProxyHosts(BuilderImpl builder, ProxyConfigProvider proxyConfigProvider) {
        if (builder.nonProxyHosts != null || proxyConfigProvider == null) {
            return builder.nonProxyHosts;
        } else {
            return proxyConfigProvider.nonProxyHosts();
        }
    }

    private static String resolvePassword(BuilderImpl builder, ProxyConfigProvider proxyConfigProvider) {
        if (!StringUtils.isEmpty(builder.password) || proxyConfigProvider == null) {
            return builder.password;
        } else {
            return proxyConfigProvider.password().orElseGet(() -> builder.password);
        }
    }

    private static String resolveUserName(BuilderImpl builder, ProxyConfigProvider proxyConfigProvider) {
        if (!StringUtils.isEmpty(builder.username) || proxyConfigProvider == null) {
            return builder.username;
        } else {
            return proxyConfigProvider.userName().orElseGet(() -> builder.username);
        }
    }

    private static int resolvePort(BuilderImpl builder, ProxyConfigProvider proxyConfigProvider) {
        if (builder.port != 0 || proxyConfigProvider == null) {
            return builder.port;
        } else {
            return proxyConfigProvider.port();
        }
    }

    private static String resolveHost(BuilderImpl builder, ProxyConfigProvider proxyConfigProvider) {
        if (builder.host != null || proxyConfigProvider == null) {
            return builder.host;
        } else {
            return proxyConfigProvider.host();
        }
    }

    public static Builder builder() {
        return new BuilderImpl();
    }

    /**
     * @return The proxy scheme.
     */
    public String scheme() {
        return scheme;
    }

    /**
     * @return The proxy host from the configuration if set, else from the "https.proxyHost" or "http.proxyHost" system property,
     * based on the scheme used, if @link ProxyConfiguration.Builder#useSystemPropertyValues(Boolean)} is set to true
     */
    public String host() {
        return host;
    }

    /**
     * @return The proxy port from the configuration if set, else from the "https.proxyPort" or "http.proxyPort" system
     * property, based on the scheme used, if {@link ProxyConfiguration.Builder#useSystemPropertyValues(Boolean)} is set to true
     */
    public int port() {
        return port;
    }

    /**
     * @return The proxy username from the configuration if set, else from the "https.proxyUser" or "http.proxyUser" system
     * property, based on the scheme used, if {@link ProxyConfiguration.Builder#useSystemPropertyValues(Boolean)} is set to true
     * */
    public String username() {
        return username;
    }

    /**
     * @return The proxy password from the configuration if set, else from the "https.proxyPassword" or "http.proxyPassword"
     * system property, based on the scheme used, if {@link ProxyConfiguration.Builder#useSystemPropertyValues(Boolean)} is set
     * to true
     * */
    public String password() {
        return password;
    }

    /**
     * @return The set of hosts that should not be proxied. If the value is not set, the value present by "http.nonProxyHost"
     * system property is returned. If system property is also not set, an unmodifiable empty set is returned.
     */
    public Set<String> nonProxyHosts() {
        return Collections.unmodifiableSet(nonProxyHosts != null ? nonProxyHosts : Collections.emptySet());
    }

    /**
     * @return The auth scheme to use to authenticate with the proxy.
     */
    public ProxyAuthScheme proxyAuthScheme() {
        return proxyAuthScheme;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (o == null || getClass() != o.getClass()) {
            return false;
        }

        ProxyConfiguration that = (ProxyConfiguration) o;

        if (port != that.port) {
            return false;
        }

        if (scheme != null ? !scheme.equals(that.scheme) : that.scheme != null) {
            return false;
        }

        if (host != null ? !host.equals(that.host) : that.host != null) {
            return false;
        }

        if (username != null ? !username.equals(that.username) : that.username != null) {
            return false;
        }

        if (password != null ? !password.equals(that.password) : that.password != null) {
            return false;
        }

        if (proxyAuthScheme != null ? !proxyAuthScheme.equals(that.proxyAuthScheme) : that.proxyAuthScheme != null) {
            return false;
        }

        return nonProxyHosts.equals(that.nonProxyHosts);

    }

    @Override
    public int hashCode() {
        int result = scheme != null ? scheme.hashCode() : 0;
        result = 31 * result + (host != null ? host.hashCode() : 0);
        result = 31 * result + port;
        result = 31 * result + nonProxyHosts.hashCode();
        result = 31 * result + (username != null ? username.hashCode() : 0);
        result = 31 * result + (password != null ? password.hashCode() : 0);
        result = 31 * result + (proxyAuthScheme != null ? proxyAuthScheme.hashCode() : 0);
        return result;
    }

    @Override
    public Builder toBuilder() {
        return new BuilderImpl(this);
    }

    /**
     * Builder for {@link ProxyConfiguration}.
     */
    public interface Builder extends CopyableBuilder<Builder, ProxyConfiguration> {

        /**
         * Set the hostname of the proxy.
         *
         * @param host The proxy host.
         * @return This object for method chaining.
         */
        Builder host(String host);

        /**
         * Set the port that the proxy expects connections on.
         *
         * @param port The proxy port.
         * @return This object for method chaining.
         */
        Builder port(int port);

        /**
         * The HTTP scheme to use for connecting to the proxy. Valid values are {@code http} and {@code https}.
         * <p>
         * The client defaults to {@code http} if none is given.
         *
         * @param scheme The proxy scheme.
         * @return This object for method chaining.
         */
        Builder scheme(String scheme);

        /**
         * Set the set of hosts that should not be proxied. Any request whose host portion matches one of these entries will be
         * sent to the remote host directly instead of through the proxy.
         * <p>Each entry is compared against the request host name, ignoring case. Every character of an entry is literal
         * except {@code *}, which matches any run of characters, including none. For example, {@code *.example.com} matches
         * {@code a.example.com} but not {@code example.com}, and a bare {@code *} matches every host. Entries are never
         * interpreted as regular expressions.
         *
         * @param nonProxyHosts The set of hosts that should not be proxied.
         * @return This object for method chaining.
         */
        Builder nonProxyHosts(Set<String> nonProxyHosts);

        /**
         * Configure the auth scheme to use to authenticate with the proxy.
         * <p>
         * If unset and {@link #username(String)} and {@link #password(String)} are set, the client will
         * assume {@link ProxyAuthScheme#BASIC} auth.
         * <p>
         * If set to {@link ProxyAuthScheme#BASIC}, {@link #username(String)} and {@link #password(String)} must also be
         * configured (directly, or resolved from system properties or environment variables), otherwise
         * {@link Builder#build()} throws {@link IllegalArgumentException}.
         * <p>
         * If set to {@link ProxyAuthScheme#NEGOTIATE}, credentials come from the Kerberos ticket cache rather than from this
         * configuration, and any configured username and password are ignored. See {@link ProxyAuthScheme#NEGOTIATE} for the
         * environment it requires and for how a missing or expired ticket surfaces.
         *
         * @param proxyAuthScheme The auth scheme.
         * @return This object for method chaining.
         */
        Builder proxyAuthScheme(ProxyAuthScheme proxyAuthScheme);

        /**
         * Set the username used to authenticate with the proxy username.
         *
         * @param username The proxy username.
         * @return This object for method chaining.
         */
        Builder username(String username);

        /**
         * Set the password used to authenticate with the proxy password.
         *
         * @param password The proxy password.
         * @return This object for method chaining.
         */
        Builder password(String password);

        /**
         * Set the option whether to use system property values from {@link ProxySystemSetting} if any of the config options
         * are missing. The value is set to "true" by default which means SDK will automatically use system property values if
         * options are not provided during building the {@link ProxyConfiguration} object. To disable this behaviour, set this
         * value to false.It is important to note that when this property is set to "true," all proxy settings will exclusively
         * be obtained from System Property Values, and no partial settings will be obtained from Environment Variable Values.
         * <p>Pipe-separated host names in the {@code http.nonProxyHosts} system property indicate multiple hosts to exclude
         * from proxy settings. Surrounding empty spaces around each host name are trimmed, so both {@code "a.com|b.com"} and
         * {@code "a.com | b.com"} are accepted. Each entry is matched the same way as the entries given to
         * {@link #nonProxyHosts(Set)}: case-insensitively, with {@code *} as the only wildcard and every other character
         * literal. For example, {@code *.example.com} matches {@code a.example.com} but not {@code example.com}, and a bare
         * {@code *} matches every host. CIDR ranges such as {@code 10.0.0.0/8} are not supported. The AWS CRT HTTP clients
         * match these entries differently: for them, {@code *.example.com} also matches {@code example.com}.
         *
         * @param useSystemPropertyValues The option whether to use system property values
         * @return This object for method chaining.
         */
        Builder useSystemPropertyValues(Boolean useSystemPropertyValues);


        /**
         * Set the option whether to use environment variable values for {@link ProxyEnvironmentSetting} if any of the config
         * options are missing. The value is set to "true" by default, enabling the SDK to automatically use environment variable
         * values for proxy configuration options that are not provided during building the {@link ProxyConfiguration} object. To
         * disable this behavior, set this value to "false".It is important to note that when this property is set to "true," all
         * proxy settings will exclusively originate from Environment Variable Values, and no partial settings will be obtained
         * from System Property Values.
         * <p>Comma-separated host names in the NO_PROXY environment variable indicate multiple hosts to exclude from
         * proxy settings. Surrounding empty spaces around each host name are trimmed, so both {@code "a.com,b.com"} and
         * {@code "a.com, b.com"} are accepted. Each entry is matched the same way as the entries given to
         * {@link #nonProxyHosts(Set)}: case-insensitively, with {@code *} as the only wildcard and every other character
         * literal. For example, {@code *.example.com} matches {@code a.example.com} but not {@code example.com}, and a bare
         * {@code *} matches every host. CIDR ranges such as {@code 10.0.0.0/8} are not supported. The AWS CRT HTTP clients
         * match these entries differently: for them, {@code *.example.com} also matches {@code example.com}.
         *
         * @param useEnvironmentVariablesValues The option whether to use environment variable values
         * @return This object for method chaining.
         */
        Builder useEnvironmentVariableValues(Boolean useEnvironmentVariablesValues);

    }

    private static final class BuilderImpl implements Builder {
        private String scheme = "http";
        private String host;
        private int port = 0;
        private ProxyAuthScheme proxyAuthScheme;
        private String username;
        private String password;
        private Set<String> nonProxyHosts;
        private Boolean useSystemPropertyValues = Boolean.TRUE;
        private Boolean useEnvironmentVariablesValues = Boolean.TRUE;

        private BuilderImpl() {
        }

        private BuilderImpl(ProxyConfiguration proxyConfiguration) {
            this.useSystemPropertyValues = proxyConfiguration.useSystemPropertyValues;
            this.useEnvironmentVariablesValues = proxyConfiguration.useEnvironmentVariablesValues;
            this.scheme = proxyConfiguration.scheme;
            this.host = proxyConfiguration.host;
            this.port = proxyConfiguration.port;
            this.nonProxyHosts = proxyConfiguration.nonProxyHosts != null ?
                                 new HashSet<>(proxyConfiguration.nonProxyHosts) : null;
            this.proxyAuthScheme = proxyConfiguration.proxyAuthScheme;
            this.username = proxyConfiguration.username;
            this.password = proxyConfiguration.password;
        }

        @Override
        public Builder scheme(String scheme) {
            this.scheme = scheme;
            return this;
        }

        @Override
        public Builder host(String host) {
            this.host = host;
            return this;
        }

        @Override
        public Builder port(int port) {
            this.port = port;
            return this;
        }

        @Override
        public Builder nonProxyHosts(Set<String> nonProxyHosts) {
            if (nonProxyHosts != null) {
                this.nonProxyHosts = new HashSet<>(nonProxyHosts);
            } else {
                this.nonProxyHosts = Collections.emptySet();
            }
            return this;
        }

        @Override
        public Builder proxyAuthScheme(ProxyAuthScheme proxyAuthScheme) {
            this.proxyAuthScheme = proxyAuthScheme;
            return this;
        }

        @Override
        public Builder username(String username) {
            this.username = username;
            return this;
        }

        @Override
        public Builder password(String password) {
            this.password = password;
            return this;
        }

        @Override
        public Builder useSystemPropertyValues(Boolean useSystemPropertyValues) {
            this.useSystemPropertyValues = useSystemPropertyValues;
            return this;
        }

        public void setUseSystemPropertyValues(Boolean useSystemPropertyValues) {
            useSystemPropertyValues(useSystemPropertyValues);
        }

        @Override
        public Builder useEnvironmentVariableValues(Boolean useEnvironmentVariablesValues) {
            this.useEnvironmentVariablesValues = useEnvironmentVariablesValues;
            return this;
        }

        public void setUseEnvironmentVariablesValues(Boolean useEnvironmentVariablesValues) {
            useEnvironmentVariableValues(useEnvironmentVariablesValues);
        }

        @Override
        public ProxyConfiguration build() {
            return new ProxyConfiguration(this);
        }
    }
}