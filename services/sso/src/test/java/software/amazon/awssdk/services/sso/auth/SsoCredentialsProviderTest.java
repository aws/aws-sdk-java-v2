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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.token.credentials.SdkTokenExpiredException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.useragent.BusinessMetricFeatureId;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
import software.amazon.awssdk.services.sso.SsoClient;
import software.amazon.awssdk.services.sso.model.GetRoleCredentialsRequest;
import software.amazon.awssdk.services.sso.model.GetRoleCredentialsResponse;
import software.amazon.awssdk.services.sso.model.RoleCredentials;
import software.amazon.awssdk.services.sso.model.UnauthorizedException;
import software.amazon.awssdk.testutils.LogCaptor;

/**
 * Validates the functionality of {@link SsoCredentialsProvider}.
 */
public class SsoCredentialsProviderTest {

    private SsoClient ssoClient;

    @Test
    public void cachingDoesNotApplyToExpiredSession() {
        callClientWithCredentialsProvider(Instant.now().minus(Duration.ofSeconds(5)), 2, false);
        callClient(verify(ssoClient, times(2)), Mockito.any());
    }

    @Test
    public void cachingDoesNotApplyToExpiredSession_OverridePrefetchAndStaleTimes() {
        callClientWithCredentialsProvider(Instant.now().minus(Duration.ofSeconds(5)), 2, true);
        callClient(verify(ssoClient, times(2)), Mockito.any());
    }

    /**
     * The initial fetch returns expired credentials: they are used without a refresh backoff, so the second call refreshes.
     * SSO returns expired credentials again, which is a failed refresh that arms the backoff, so the third call does not
     * call SSO.
     */
    @Test
    public void expiredSessionReturnedAgainOnRefresh_ssoNotCalledAgainDuringBackoff() {
        callClientWithCredentialsProvider(Instant.now().minus(Duration.ofSeconds(5)), 3, false);
        callClient(verify(ssoClient, times(2)), Mockito.any());
    }

    @Test
    public void expiredSessionReturnedAgainOnRefresh_ssoNotCalledAgainDuringBackoff_OverridePrefetchAndStaleTimes() {
        callClientWithCredentialsProvider(Instant.now().minus(Duration.ofSeconds(5)), 3, true);
        callClient(verify(ssoClient, times(2)), Mockito.any());
    }

    @Test
    public void cachingAppliesToNonExpiredSession() {
        callClientWithCredentialsProvider(Instant.now().plus(Duration.ofHours(5)), 2, false);
        callClient(verify(ssoClient, times(1)), Mockito.any());
    }

    @Test
    public void cachingAppliesToNonExpiredSession_OverridePrefetchAndStaleTimes() {
        callClientWithCredentialsProvider(Instant.now().plus(Duration.ofHours(5)), 2, true);
        callClient(verify(ssoClient, times(1)), Mockito.any());
    }

    /**
     * A 90 second session is shorter than the 5 minute advisory refresh window it selects, so it is inside that window as
     * soon as SSO returns it and the next call refreshes.
     */
    @Test
    public void expiringCredentialsAreRefreshedOnTheFollowingCall() {
        callClientWithCredentialsProvider(Instant.now().plusSeconds(90), 2, false);
        callClient(verify(ssoClient, times(2)), Mockito.any());
    }

    @Test
    public void distantExpiringCredentialsUpdatedInBackground_OverridePrefetchAndStaleTimes() throws InterruptedException {
        callClientWithCredentialsProvider(Instant.now().plusSeconds(90), 2, true);

        Instant endCheckTime = Instant.now().plus(Duration.ofSeconds(5));
        while (Mockito.mockingDetails(ssoClient).getInvocations().size() < 2 && endCheckTime.isAfter(Instant.now())) {
            Thread.sleep(100);
        }

        callClient(verify(ssoClient, times(2)), Mockito.any());
    }

    /**
     * The advisory refresh window must be honored exactly, rather than being jittered to some later point. Here the
     * configured window covers the credential's entire lifetime, so the advisory window opens the moment the credentials are
     * issued and the very next call must contact SSO. A jittered window would instead open at a random point up to a minute
     * before the mandatory refresh window, and the second call would be served from the cache.
     */
    @Test
    public void resolveCredentials_advisoryWindowIsNotJittered() {
        ssoClient = mock(SsoClient.class);
        Duration lifetime = Duration.ofMinutes(10);
        RoleCredentials credentials = RoleCredentials.builder()
                                                     .accessKeyId("a")
                                                     .secretAccessKey("b")
                                                     .sessionToken("c")
                                                     .expiration(Instant.now().plus(lifetime).toEpochMilli())
                                                     .build();
        Supplier<GetRoleCredentialsRequest> supplier = getRequestSupplier();
        when(ssoClient.getRoleCredentials(supplier.get())).thenReturn(getResponse(credentials));

        try (SsoCredentialsProvider credentialsProvider = SsoCredentialsProvider.builder()
                                                                               .refreshRequest(supplier)
                                                                               .prefetchTime(lifetime)
                                                                               .ssoClient(ssoClient)
                                                                               .build()) {
            credentialsProvider.resolveCredentials();
            callClient(verify(ssoClient, times(1)), Mockito.any());

            credentialsProvider.resolveCredentials();
            callClient(verify(ssoClient, times(2)), Mockito.any());
        }
    }

    @Test
    public void refreshFailureReturnsCachedCredentials_staticStability() {
        ssoClient = mock(SsoClient.class);
        RoleCredentials credentials = RoleCredentials.builder()
                                                     .accessKeyId("a")
                                                     .secretAccessKey("b")
                                                     .sessionToken("c")
                                                     .expiration(Instant.now().minus(Duration.ofSeconds(5)).toEpochMilli())
                                                     .build();

        Supplier<GetRoleCredentialsRequest> supplier = getRequestSupplier();
        GetRoleCredentialsResponse response = getResponse(credentials);

        // First call succeeds, second call fails with transient error
        when(ssoClient.getRoleCredentials(supplier.get()))
            .thenReturn(response)
            .thenThrow(SdkClientException.create("SSO service unavailable"));

        try (SsoCredentialsProvider credentialsProvider = SsoCredentialsProvider.builder()
                                                                               .refreshRequest(supplier)
                                                                               .ssoClient(ssoClient)
                                                                               .build();
             LogCaptor logCaptor = LogCaptor.create(Level.WARN)) {
            // First call succeeds and caches credentials
            AwsSessionCredentials firstResult = (AwsSessionCredentials) credentialsProvider.resolveCredentials();
            assertThat(firstResult.accessKeyId()).isEqualTo("a");

            // Second call should return cached credentials because ALLOW is set
            AwsSessionCredentials secondResult = (AwsSessionCredentials) credentialsProvider.resolveCredentials();
            assertThat(secondResult.accessKeyId()).isEqualTo("a");
            assertThat(secondResult.secretAccessKey()).isEqualTo("b");
            assertThat(secondResult.sessionToken()).isEqualTo("c");

            // The refresh failure warning names the provider.
            assertThat(logCaptor.loggedEvents())
                .map(event -> event.getMessage().getFormattedMessage())
                .filteredOn(message -> message.contains("Credential refresh failed"))
                .singleElement()
                .asString()
                .startsWith("(SsoCredentialsProvider()) ");
        }
    }

    @Test
    public void unauthorizedException_bypassesStaticStability() {
        ssoClient = mock(SsoClient.class);
        RoleCredentials credentials = RoleCredentials.builder()
                                                     .accessKeyId("a")
                                                     .secretAccessKey("b")
                                                     .sessionToken("c")
                                                     .expiration(Instant.now().minus(Duration.ofSeconds(5)).toEpochMilli())
                                                     .build();

        Supplier<GetRoleCredentialsRequest> supplier = getRequestSupplier();
        GetRoleCredentialsResponse response = getResponse(credentials);

        UnauthorizedException unauthorizedException = (UnauthorizedException) UnauthorizedException.builder()
            .message("Token is expired")
            .build();

        // First call succeeds, second call fails with UnauthorizedException
        when(ssoClient.getRoleCredentials(supplier.get()))
            .thenReturn(response)
            .thenThrow(unauthorizedException);

        try (SsoCredentialsProvider credentialsProvider = SsoCredentialsProvider.builder()
                                                                               .refreshRequest(supplier)
                                                                               .ssoClient(ssoClient)
                                                                               .build()) {
            // First call succeeds and caches credentials
            AwsSessionCredentials firstResult = (AwsSessionCredentials) credentialsProvider.resolveCredentials();
            assertThat(firstResult.accessKeyId()).isEqualTo("a");

            // Second call should throw UnauthorizedException directly (bypasses static stability)
            assertThatThrownBy(credentialsProvider::resolveCredentials)
                .isInstanceOf(UnauthorizedException.class)
                .hasMessageContaining("Token is expired");
        }
    }

    @Test
    public void expiredTokenException_bypassesStaticStability() {
        ssoClient = mock(SsoClient.class);

        ExpiredTokenException expiredTokenException = (ExpiredTokenException) ExpiredTokenException.builder()
            .message("The SSO session associated with this profile has expired")
            .build();

        // Request supplier throws ExpiredTokenException (client-side token expiry)
        Supplier<GetRoleCredentialsRequest> expiredSupplier = () -> {
            throw expiredTokenException;
        };

        try (SsoCredentialsProvider credentialsProvider = SsoCredentialsProvider.builder()
                                                                               .refreshRequest(expiredSupplier)
                                                                               .ssoClient(ssoClient)
                                                                               .build()) {
            // Should throw ExpiredTokenException directly (bypasses static stability)
            assertThatThrownBy(credentialsProvider::resolveCredentials)
                .isInstanceOf(ExpiredTokenException.class)
                .hasMessageContaining("The SSO session associated with this profile has expired");
        }
    }

    @Test
    public void unauthorizedException_cachedBriefly_immediateRetryDoesNotCallSso() {
        ssoClient = mock(SsoClient.class);
        RoleCredentials credentials = RoleCredentials.builder()
                                                     .accessKeyId("a")
                                                     .secretAccessKey("b")
                                                     .sessionToken("c")
                                                     .expiration(Instant.now().minus(Duration.ofSeconds(5)).toEpochMilli())
                                                     .build();

        Supplier<GetRoleCredentialsRequest> supplier = getRequestSupplier();
        GetRoleCredentialsResponse response = getResponse(credentials);

        UnauthorizedException unauthorizedException = (UnauthorizedException) UnauthorizedException.builder()
            .message("Token is expired")
            .build();

        // First call succeeds, second call fails with UnauthorizedException
        when(ssoClient.getRoleCredentials(supplier.get()))
            .thenReturn(response)
            .thenThrow(unauthorizedException);

        try (SsoCredentialsProvider credentialsProvider = SsoCredentialsProvider.builder()
                                                                               .refreshRequest(supplier)
                                                                               .ssoClient(ssoClient)
                                                                               .build()) {
            // First call succeeds and caches credentials
            credentialsProvider.resolveCredentials();

            // Second call triggers refresh, hits non-recoverable UnauthorizedException — thrown and cached
            assertThatThrownBy(credentialsProvider::resolveCredentials)
                .isInstanceOf(UnauthorizedException.class);

            // Third call: immediate retry — should re-raise cached error without calling SSO
            assertThatThrownBy(credentialsProvider::resolveCredentials)
                .isInstanceOf(UnauthorizedException.class);

            // Verify SSO was called only twice: initial fetch + one failed refresh.
            // The third resolveCredentials() re-raised the cached error without contacting SSO.
            callClient(verify(ssoClient, times(2)), Mockito.any());
        }
    }

    @Test
    public void expiredTokenException_cachedBriefly_immediateRetryDoesNotCallSso() {
        ssoClient = mock(SsoClient.class);

        ExpiredTokenException expiredTokenException = (ExpiredTokenException) ExpiredTokenException.builder()
            .message("The SSO session associated with this profile has expired")
            .build();

        // Request supplier throws ExpiredTokenException (client-side token expiry)
        Supplier<GetRoleCredentialsRequest> expiredSupplier = () -> {
            throw expiredTokenException;
        };

        try (SsoCredentialsProvider credentialsProvider = SsoCredentialsProvider.builder()
                                                                               .refreshRequest(expiredSupplier)
                                                                               .ssoClient(ssoClient)
                                                                               .build()) {
            // First call: initial fetch fails with non-recoverable error
            assertThatThrownBy(credentialsProvider::resolveCredentials)
                .isInstanceOf(ExpiredTokenException.class);

            // Second call: immediate retry — should re-raise cached error without calling SSO
            assertThatThrownBy(credentialsProvider::resolveCredentials)
                .isInstanceOf(ExpiredTokenException.class);

            // Since the ExpiredTokenException is thrown by the supplier (before reaching SSO),
            // the SSO client should never have been called
            callClient(verify(ssoClient, times(0)), Mockito.any());
        }
    }

    @Test
    public void noCachedCredentials_anyFailure_throwsImmediately() {
        ssoClient = mock(SsoClient.class);

        Supplier<GetRoleCredentialsRequest> supplier = getRequestSupplier();

        // First call fails with a transient error — no cached credentials exist
        when(ssoClient.getRoleCredentials(supplier.get()))
            .thenThrow(SdkClientException.create("SSO service unavailable"));

        try (SsoCredentialsProvider credentialsProvider = SsoCredentialsProvider.builder()
                                                                               .refreshRequest(supplier)
                                                                               .ssoClient(ssoClient)
                                                                               .build()) {
            // Should throw immediately since no cached credentials exist
            assertThatThrownBy(credentialsProvider::resolveCredentials)
                .isInstanceOf(SdkClientException.class)
                .hasMessageContaining("SSO service unavailable");
        }
    }



    @Test
    public void invalidate_matchingAccessKeyId_causesRefresh() {
        ssoClient = mock(SsoClient.class);
        RoleCredentials credentials = RoleCredentials.builder()
                                                     .accessKeyId("a")
                                                     .secretAccessKey("b")
                                                     .sessionToken("c")
                                                     .expiration(Instant.now().plus(Duration.ofHours(5)).toEpochMilli())
                                                     .build();
        RoleCredentials credentials2 = RoleCredentials.builder()
                                                      .accessKeyId("x")
                                                      .secretAccessKey("y")
                                                      .sessionToken("z")
                                                      .expiration(Instant.now().plus(Duration.ofHours(5)).toEpochMilli())
                                                      .build();

        Supplier<GetRoleCredentialsRequest> supplier = getRequestSupplier();
        when(ssoClient.getRoleCredentials(supplier.get()))
            .thenReturn(getResponse(credentials))
            .thenReturn(getResponse(credentials2));

        try (SsoCredentialsProvider credentialsProvider = SsoCredentialsProvider.builder()
                                                                               .refreshRequest(supplier)
                                                                               .ssoClient(ssoClient)
                                                                               .build()) {
            AwsSessionCredentials first = (AwsSessionCredentials) credentialsProvider.resolveCredentials();
            assertThat(first.accessKeyId()).isEqualTo("a");

            AwsCredentialsIdentity identity = AwsBasicCredentials.create("a", "b");
            credentialsProvider.invalidate(identity).join();

            AwsSessionCredentials second = (AwsSessionCredentials) credentialsProvider.resolveCredentials();
            assertThat(second.accessKeyId()).isEqualTo("x");
        }
    }

    @Test
    public void invalidate_nonMatchingAccessKeyId_doesNotCauseRefresh() {
        ssoClient = mock(SsoClient.class);
        RoleCredentials credentials = RoleCredentials.builder()
                                                     .accessKeyId("a")
                                                     .secretAccessKey("b")
                                                     .sessionToken("c")
                                                     .expiration(Instant.now().plus(Duration.ofHours(5)).toEpochMilli())
                                                     .build();

        Supplier<GetRoleCredentialsRequest> supplier = getRequestSupplier();
        when(ssoClient.getRoleCredentials(supplier.get())).thenReturn(getResponse(credentials));

        try (SsoCredentialsProvider credentialsProvider = SsoCredentialsProvider.builder()
                                                                               .refreshRequest(supplier)
                                                                               .ssoClient(ssoClient)
                                                                               .build()) {
            AwsSessionCredentials first = (AwsSessionCredentials) credentialsProvider.resolveCredentials();
            assertThat(first.accessKeyId()).isEqualTo("a");

            AwsCredentialsIdentity identity = AwsBasicCredentials.create("different-key", "b");
            credentialsProvider.invalidate(identity).join();

            AwsSessionCredentials second = (AwsSessionCredentials) credentialsProvider.resolveCredentials();
            assertThat(second.accessKeyId()).isEqualTo("a");
            callClient(verify(ssoClient, times(1)), Mockito.any());
        }
    }



    /**
     * When the SSO token has expired and could not be refreshed, the cached role credentials still authorize requests, so they
     * are used, and the refresh failure is logged.
     */
    @ParameterizedTest
    @MethodSource("expiredSsoTokenErrors")
    public void resolveCredentials_whenSsoTokenExpiredAndRoleCredentialsValid_returnsCachedCredentials(
        RuntimeException expiredToken) {
        ssoClient = mock(SsoClient.class);
        AtomicReference<RuntimeException> tokenFailure = new AtomicReference<>();
        Supplier<GetRoleCredentialsRequest> supplier = failingAfterFirstRequestSupplier(tokenFailure);
        when(ssoClient.getRoleCredentials(Mockito.any(GetRoleCredentialsRequest.class)))
            .thenReturn(getResponse(roleCredentials("a", Instant.now().plusSeconds(30).toEpochMilli())));

        try (SsoCredentialsProvider credentialsProvider = SsoCredentialsProvider.builder()
                                                                               .refreshRequest(supplier)
                                                                               .ssoClient(ssoClient)
                                                                               .build();
             LogCaptor logCaptor = LogCaptor.create(Level.WARN)) {
            assertThat(credentialsProvider.resolveCredentials().accessKeyId()).isEqualTo("a");

            // The credentials expire in 30 seconds, inside the mandatory refresh window, so this call refreshes them.
            tokenFailure.set(expiredToken);
            assertThat(credentialsProvider.resolveCredentials().accessKeyId()).isEqualTo("a");
            assertThat(logCaptor.loggedEvents())
                .map(event -> event.getMessage().getFormattedMessage())
                .filteredOn(message -> message.contains("Credential refresh failed"))
                .singleElement()
                .asString()
                .contains(expiredToken.getMessage());
        }
    }

    @ParameterizedTest
    @MethodSource("expiredSsoTokenErrors")
    public void resolveCredentials_whenSsoTokenExpiredAndRoleCredentialsExpired_throws(RuntimeException expiredToken) {
        ssoClient = mock(SsoClient.class);
        AtomicReference<RuntimeException> tokenFailure = new AtomicReference<>();
        Supplier<GetRoleCredentialsRequest> supplier = failingAfterFirstRequestSupplier(tokenFailure);
        when(ssoClient.getRoleCredentials(Mockito.any(GetRoleCredentialsRequest.class)))
            .thenReturn(getResponse(roleCredentials("a", Instant.now().minusSeconds(5).toEpochMilli())));

        try (SsoCredentialsProvider credentialsProvider = SsoCredentialsProvider.builder()
                                                                               .refreshRequest(supplier)
                                                                               .ssoClient(ssoClient)
                                                                               .build()) {
            assertThat(credentialsProvider.resolveCredentials().accessKeyId()).isEqualTo("a");

            tokenFailure.set(expiredToken);
            assertThatThrownBy(credentialsProvider::resolveCredentials).isSameAs(expiredToken);
        }
    }

    /**
     * Invalidated role credentials were rejected by a service, so they no longer authorize requests, and an expired SSO token
     * is non-recoverable.
     */
    @ParameterizedTest
    @MethodSource("expiredSsoTokenErrors")
    public void resolveCredentials_whenSsoTokenExpiredAndRoleCredentialsInvalidated_throws(RuntimeException expiredToken) {
        ssoClient = mock(SsoClient.class);
        AtomicReference<RuntimeException> tokenFailure = new AtomicReference<>();
        Supplier<GetRoleCredentialsRequest> supplier = failingAfterFirstRequestSupplier(tokenFailure);
        when(ssoClient.getRoleCredentials(Mockito.any(GetRoleCredentialsRequest.class)))
            .thenReturn(getResponse(roleCredentials("a", Instant.now().plus(Duration.ofHours(5)).toEpochMilli())));

        try (SsoCredentialsProvider credentialsProvider = SsoCredentialsProvider.builder()
                                                                               .refreshRequest(supplier)
                                                                               .ssoClient(ssoClient)
                                                                               .build()) {
            assertThat(credentialsProvider.resolveCredentials().accessKeyId()).isEqualTo("a");

            credentialsProvider.invalidate(AwsBasicCredentials.create("a", "b")).join();
            tokenFailure.set(expiredToken);
            assertThatThrownBy(credentialsProvider::resolveCredentials).isSameAs(expiredToken);
        }
    }

    /**
     * A missing or malformed SSO token is non-recoverable even while the cached role credentials are valid.
     */
    @Test
    public void resolveCredentials_whenSsoTokenMissingAndRoleCredentialsValid_throws() {
        ssoClient = mock(SsoClient.class);
        AtomicReference<RuntimeException> tokenFailure = new AtomicReference<>();
        Supplier<GetRoleCredentialsRequest> supplier = failingAfterFirstRequestSupplier(tokenFailure);
        when(ssoClient.getRoleCredentials(Mockito.any(GetRoleCredentialsRequest.class)))
            .thenReturn(getResponse(roleCredentials("a", Instant.now().plusSeconds(30).toEpochMilli())));

        try (SsoCredentialsProvider credentialsProvider = SsoCredentialsProvider.builder()
                                                                               .refreshRequest(supplier)
                                                                               .ssoClient(ssoClient)
                                                                               .build()) {
            assertThat(credentialsProvider.resolveCredentials().accessKeyId()).isEqualTo("a");

            ExpiredTokenException missingToken =
                ExpiredTokenException.builder().cause(new UncheckedIOException(new IOException("no token file"))).build();
            tokenFailure.set(missingToken);
            assertThatThrownBy(credentialsProvider::resolveCredentials).isSameAs(missingToken);
        }
    }

    /**
     * The errors for an SSO token that expired and could not be refreshed: thrown by a token provider directly, or wrapped in an
     * {@link ExpiredTokenException} as the SSO token providers do.
     */
    private static Stream<RuntimeException> expiredSsoTokenErrors() {
        return Stream.of(SdkTokenExpiredException.create("Token is expired"),
                         ExpiredTokenException.builder().cause(SdkTokenExpiredException.create("Token is expired")).build());
    }

    /**
     * A request supplier that returns a request on its first call, and on later calls throws the error {@code tokenFailure}
     * holds, if any, as resolving an SSO token would.
     */
    private Supplier<GetRoleCredentialsRequest> failingAfterFirstRequestSupplier(AtomicReference<RuntimeException> tokenFailure) {
        GetRoleCredentialsRequestSupplier requests = getRequestSupplier();
        return () -> {
            RuntimeException failure = tokenFailure.get();
            if (failure != null) {
                throw failure;
            }
            return (GetRoleCredentialsRequest) requests.get();
        };
    }

    /**
     * Role credentials without an expiration, or with the model's default of 0, raise an error that names the missing member
     * on the initial fetch.
     */
    @ParameterizedTest
    @NullSource
    @ValueSource(longs = 0)
    public void resolveCredentials_whenInitialRoleCredentialsHaveNoExpiration_throwsErrorNamingMember(Long expiration) {
        ssoClient = mock(SsoClient.class);
        Supplier<GetRoleCredentialsRequest> supplier = getRequestSupplier();
        when(ssoClient.getRoleCredentials(supplier.get()))
            .thenReturn(getResponse(roleCredentials("a", expiration)));

        try (SsoCredentialsProvider credentialsProvider = SsoCredentialsProvider.builder()
                                                                               .refreshRequest(supplier)
                                                                               .ssoClient(ssoClient)
                                                                               .build()) {
            assertThatThrownBy(credentialsProvider::resolveCredentials)
                .isInstanceOf(SdkClientException.class)
                .hasMessageContaining("roleCredentials.expiration");
        }
    }

    /**
     * A refresh that returns role credentials without an expiration is a failed refresh: the cached credentials are kept and
     * SSO is not called again during the refresh backoff.
     */
    @ParameterizedTest
    @NullSource
    @ValueSource(longs = 0)
    public void resolveCredentials_whenRefreshedRoleCredentialsHaveNoExpiration_keepsCachedCredentials(Long expiration) {
        ssoClient = mock(SsoClient.class);
        Supplier<GetRoleCredentialsRequest> supplier = getRequestSupplier();
        long expiringSoon = Instant.now().plus(Duration.ofSeconds(30)).toEpochMilli();
        when(ssoClient.getRoleCredentials(supplier.get()))
            .thenReturn(getResponse(roleCredentials("a", expiringSoon)))
            .thenReturn(getResponse(roleCredentials("x", expiration)));

        try (SsoCredentialsProvider credentialsProvider = SsoCredentialsProvider.builder()
                                                                               .refreshRequest(supplier)
                                                                               .ssoClient(ssoClient)
                                                                               .build()) {
            assertThat(credentialsProvider.resolveCredentials().accessKeyId()).isEqualTo("a");
            assertThat(credentialsProvider.resolveCredentials().accessKeyId()).isEqualTo("a");
            assertThat(credentialsProvider.resolveCredentials().accessKeyId()).isEqualTo("a");
            callClient(verify(ssoClient, times(2)), Mockito.any());
        }
    }

    @Test
    public void resolveCredentials_whenResponseHasNoRoleCredentials_throwsErrorNamingMember() {
        ssoClient = mock(SsoClient.class);
        Supplier<GetRoleCredentialsRequest> supplier = getRequestSupplier();
        when(ssoClient.getRoleCredentials(supplier.get())).thenReturn(GetRoleCredentialsResponse.builder().build());

        try (SsoCredentialsProvider credentialsProvider = SsoCredentialsProvider.builder()
                                                                               .refreshRequest(supplier)
                                                                               .ssoClient(ssoClient)
                                                                               .build()) {
            assertThatThrownBy(credentialsProvider::resolveCredentials)
                .isInstanceOf(SdkClientException.class)
                .hasMessageContaining("'roleCredentials'");
        }
    }

    private static RoleCredentials roleCredentials(String accessKeyId, Long expiration) {
        return RoleCredentials.builder()
                              .accessKeyId(accessKeyId)
                              .secretAccessKey("b")
                              .sessionToken("c")
                              .expiration(expiration)
                              .build();
    }

    private GetRoleCredentialsRequestSupplier getRequestSupplier() {
        return new GetRoleCredentialsRequestSupplier(GetRoleCredentialsRequest.builder()
                                                                              .accountId("123456789")
                                                                              .build(),
                                                     "cachedToken");
    }

    private GetRoleCredentialsResponse getResponse(RoleCredentials roleCredentials) {
        return GetRoleCredentialsResponse.builder().roleCredentials(roleCredentials).build();
    }

    private GetRoleCredentialsResponse callClient(SsoClient ssoClient, GetRoleCredentialsRequest request) {
        return ssoClient.getRoleCredentials(request);
    }

    private void callClientWithCredentialsProvider(Instant credentialsExpirationDate, int numTimesInvokeCredentialsProvider,
                                                   boolean overrideStaleAndPrefetchTimes) {
        ssoClient = mock(SsoClient.class);
        RoleCredentials credentials = RoleCredentials.builder().accessKeyId("a").secretAccessKey("b").sessionToken("c")
                                                     .expiration(credentialsExpirationDate.toEpochMilli()).build();

        Supplier<GetRoleCredentialsRequest> supplier = getRequestSupplier();
        GetRoleCredentialsResponse response = getResponse(credentials);

        when(ssoClient.getRoleCredentials(supplier.get())).thenReturn(response);

        SsoCredentialsProvider.Builder ssoCredentialsProviderBuilder = SsoCredentialsProvider.builder().refreshRequest(supplier);

        if(overrideStaleAndPrefetchTimes) {
            ssoCredentialsProviderBuilder.staleTime(Duration.ofMinutes(2));
            ssoCredentialsProviderBuilder.prefetchTime(Duration.ofMinutes(4));
        }

        try (SsoCredentialsProvider credentialsProvider = ssoCredentialsProviderBuilder.ssoClient(ssoClient).build()) {
            if(overrideStaleAndPrefetchTimes) {
                assertThat(credentialsProvider.staleTime()).as("stale time").isEqualTo(Duration.ofMinutes(2));
                assertThat(credentialsProvider.prefetchTime()).as("prefetch time").isEqualTo(Duration.ofMinutes(4));
            } else {
                assertThat(credentialsProvider.staleTime()).as("stale time").isEqualTo(Duration.ofMinutes(1));
                assertThat(credentialsProvider.prefetchTime()).as("prefetch time").isNull();
            }

            for (int i = 0; i < numTimesInvokeCredentialsProvider; ++i) {
                AwsSessionCredentials actualCredentials = (AwsSessionCredentials) credentialsProvider.resolveCredentials();
                assertThat(actualCredentials.accessKeyId()).isEqualTo("a");
                assertThat(actualCredentials.secretAccessKey()).isEqualTo("b");
                assertThat(actualCredentials.sessionToken()).isEqualTo("c");
                assertThat(actualCredentials.providerName()).isPresent().contains(BusinessMetricFeatureId.CREDENTIALS_SSO.value());
                assertThat(actualCredentials.accountId()).isPresent().contains("123456789");
            }
        }

    }

    private static final class GetRoleCredentialsRequestSupplier implements Supplier {
        private final GetRoleCredentialsRequest request;
        private final String cachedToken;

        GetRoleCredentialsRequestSupplier(GetRoleCredentialsRequest request,
                                          String cachedToken) {
            this.request = request;
            this.cachedToken = cachedToken;
        }

        @Override
        public Object get() {
            return request.toBuilder().accessToken(cachedToken).build();
        }

    }

}