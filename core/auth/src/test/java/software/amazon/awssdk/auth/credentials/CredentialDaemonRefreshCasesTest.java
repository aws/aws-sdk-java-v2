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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.protocols.jsoncore.JsonNode;
import software.amazon.awssdk.protocols.jsoncore.JsonNodeParser;
import software.amazon.awssdk.testutils.EnvironmentVariableHelper;
import software.amazon.awssdk.utils.cache.CachedSupplier;
import software.amazon.awssdk.utils.cache.RefreshResult;

/**
 * Runs the shared credential refresh test cases with the credential daemon as the credential source. A recoverable
 * {@code error} is {@link CredentialDaemonException#NOT_RUNNING} (the call times out), each {@code nonRecoverableError} case
 * runs once for each non-recoverable error that a daemon reply can cause, and {@code staleCredentials} is a reply whose
 * {@code expires_at} is in the past.
 */
class CredentialDaemonRefreshCasesTest {
    private static final String CASES = "credential-refresh-tests.json";
    private static final List<String> NON_RECOVERABLE = Arrays.asList(CredentialDaemonException.REAUTH_REQUIRED,
                                                                      CredentialDaemonException.CREDENTIAL_NOT_FOUND,
                                                                      CredentialDaemonException.UNSUPPORTED_MATERIAL);
    private static final Map<String, Duration> SEED_EXPIRES_IN = new HashMap<>();
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(1);
    private static final long DEFAULT_LIFETIME_SECONDS = 3600;
    private static final long DEFAULT_BACKOFF_SECONDS = 75;

    static {
        SEED_EXPIRES_IN.put("valid", Duration.ofMinutes(20));
        SEED_EXPIRES_IN.put("advisory", Duration.ofMinutes(4));
        SEED_EXPIRES_IN.put("mandatory", Duration.ofSeconds(30));
        SEED_EXPIRES_IN.put("expired", Duration.ofSeconds(-30));
    }

    private final EnvironmentVariableHelper env = new EnvironmentVariableHelper();
    private final AdjustableClock clock = new AdjustableClock(Instant.parse("2026-11-01T00:00:00Z"));
    private FakeCredentialDaemon daemon;
    private CredentialDaemonCredentialsProvider provider;
    private CachedSupplier<?> cache;
    private volatile String response;
    private volatile long lifetimeSeconds;
    private volatile boolean contactedUnexpectedly;
    private JsonNode given;
    private volatile int fetches;

    @BeforeEach
    void setup() throws Exception {
        assumeTrue(FakeCredentialDaemon.isSupported());
        daemon = FakeCredentialDaemon.start(request -> {
            String reply = reply();
            return reply == null ? FakeCredentialDaemon.NO_REPLY : FakeCredentialDaemon.line(reply);
        });
        env.set("AWS_CREDENTIAL_DAEMON_SOCKET", daemon.socketPath().toString());
    }

    @AfterEach
    void teardown() {
        env.reset();
        if (provider != null) {
            provider.close();
        }
        if (daemon != null) {
            daemon.close();
        }
    }

    static Stream<Arguments> cases() throws IOException {
        List<Arguments> cases = new ArrayList<>();
        try (InputStream in = CredentialDaemonRefreshCasesTest.class.getResourceAsStream(CASES)) {
            for (JsonNode testCase : JsonNodeParser.create().parse(in).asArray()) {
                String id = testCase.field("id").get().asString();
                boolean usesNonRecoverable = testCase.field("steps").get().asArray().stream()
                                                     .anyMatch(step -> "nonRecoverableError".equals(string(step, "response")));
                if (!usesNonRecoverable) {
                    cases.add(Arguments.of(id, testCase, null));
                    continue;
                }
                for (String code : NON_RECOVERABLE) {
                    cases.add(Arguments.of(id + "[" + code + "]", testCase, code));
                }
            }
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void refreshCase(String name, JsonNode testCase, String nonRecoverable) throws Exception {
        given = testCase.field("given").get();
        CredentialDaemonCredentialsProvider.Builder builder =
            ((CredentialDaemonCredentialsProvider.BuilderImpl) CredentialDaemonCredentialsProvider.builder())
                .clock(clock)
                .credentialName("dev")
                .callTimeout(CALL_TIMEOUT);
        number(given, "configuredAdvisoryWindowSeconds").ifPresent(s -> builder.prefetchTime(Duration.ofSeconds(s)));
        provider = builder.build();
        cache = (CachedSupplier<?>) field(provider, "credentialCache");
        set(cache, "jitterRandom", new PinnedRandom(number(given, "refreshBackoffSeconds").orElse(DEFAULT_BACKOFF_SECONDS)));

        if (!"none".equals(string(given, "cachedCredentials"))) {
            arm("seed", DEFAULT_LIFETIME_SECONDS);
            provider.resolveCredentials();
        }

        for (JsonNode step : testCase.field("steps").get().asArray()) {
            String type = string(step, "type");
            if ("advanceTime".equals(type)) {
                clock.advance(Duration.ofSeconds(number(step, "seconds").get()));
            } else if ("invalidate".equals(type)) {
                provider.invalidate(AwsBasicCredentials.create(string(step, "rejectedAccessKeyId"), "secret")).join();
            } else {
                getCredentials(step, nonRecoverable);
            }
        }
        assertThat(contactedUnexpectedly).as("the daemon was called when the case expected no call").isFalse();
    }

    private void getCredentials(JsonNode step, String nonRecoverable) throws Exception {
        String stepResponse = string(step, "response");
        if ("nonRecoverableError".equals(stepResponse)) {
            stepResponse = nonRecoverable;
        }
        arm(stepResponse, number(step, "lifetimeSeconds").orElse(DEFAULT_LIFETIME_SECONDS));
        Instant nextAllowedRefresh = (Instant) field(cache, "nextAllowedRefreshTime");
        boolean rateLimited = nextAllowedRefresh != null && clock.instant().isBefore(nextAllowedRefresh);
        String cachedAccessKeyId = cachedAccessKeyId();
        int requests = daemon.requests().size();

        Map<String, Object> actual = new HashMap<>();
        try {
            String accessKeyId = provider.resolveCredentials().accessKeyId();
            boolean newCredentials = !accessKeyId.equals(cachedAccessKeyId);
            actual.put("result", newCredentials ? "newCredentials" : "cachedCredentials");
            if (newCredentials) {
                RefreshResult<?> cached = (RefreshResult<?>) field(cache, "cachedValue");
                actual.put("advisoryWindowSeconds", Duration.between(cached.prefetchTime(), cached.expiration()).getSeconds());
            }
        } catch (CredentialDaemonException e) {
            if (NON_RECOVERABLE.contains(e.errorCode())) {
                if (stepResponse != null && NON_RECOVERABLE.contains(stepResponse)) {
                    assertThat(e.errorCode()).isEqualTo(stepResponse);
                }
                actual.put("result", "nonRecoverableError");
            } else {
                assertThat(cachedAccessKeyId).as("a recoverable error with cached credentials").isNull();
                assertThat(e.errorCode()).isEqualTo(CredentialDaemonException.NOT_RUNNING);
                actual.put("result", "noCredentialsError");
            }
        } finally {
            response = null;
        }
        actual.put("sourceContacted", daemon.requests().size() != requests);
        actual.put("rateLimited", rateLimited);

        for (Map.Entry<String, JsonNode> expected : step.field("expected").get().asObject().entrySet()) {
            JsonNode value = expected.getValue();
            Object expectedValue = value.isBoolean() ? (Object) value.asBoolean()
                                   : value.isNumber() ? (Object) Long.parseLong(value.asNumber())
                                   : value.asString();
            assertThat(actual.get(expected.getKey())).as(expected.getKey()).isEqualTo(expectedValue);
        }
    }

    private void arm(String stepResponse, long stepLifetimeSeconds) {
        lifetimeSeconds = stepLifetimeSeconds;
        response = stepResponse;
    }

    private String reply() {
        String current = response;
        if (current == null) {
            contactedUnexpectedly = true;
            return FakeCredentialDaemon.errorReply("UNEXPECTED_CALL", "unexpected call");
        }
        Instant now = clock.instant();
        Instant expiresAt = now.plusSeconds(lifetimeSeconds);
        fetches++;
        switch (current) {
            case "seed":
                return FakeCredentialDaemon.successReply(string(given, "accessKeyId", "ORIGINAL-ACCESS"),
                                                         now.plus(SEED_EXPIRES_IN.get(string(given, "cachedCredentials"))));
            case "freshCredentials":
                return FakeCredentialDaemon.successReply("NEW-ACCESS-" + fetches, expiresAt);
            case "staleCredentials":
                return FakeCredentialDaemon.successReply("STALE-ACCESS-" + fetches, now.minusSeconds(30));
            case "sameCredentials":
                return FakeCredentialDaemon.successReply(cachedAccessKeyId(), expiresAt);
            case "error":
                // No reply: the call times out, so the provider raises NOT_RUNNING.
                return null;
            case CredentialDaemonException.UNSUPPORTED_MATERIAL:
                return "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"material\":{\"type\":\"bearer\",\"token\":\"t\"},"
                       + "\"expires_at\":\"" + expiresAt + "\"}}";
            default:
                return FakeCredentialDaemon.errorReply(current, "injected " + current);
        }
    }

    private String cachedAccessKeyId() {
        try {
            RefreshResult<?> cached = (RefreshResult<?>) field(cache, "cachedValue");
            return cached == null ? null : ((AwsCredentials) cached.value()).accessKeyId();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String string(JsonNode node, String name) {
        return string(node, name, null);
    }

    private static String string(JsonNode node, String name, String defaultValue) {
        return node.field(name).filter(n -> !n.isNull()).map(JsonNode::asString).orElse(defaultValue);
    }

    private static Optional<Long> number(JsonNode node, String name) {
        return node.field(name).map(n -> Long.parseLong(n.asNumber()));
    }

    private static Object field(Object target, String name) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void set(Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    /**
     * Pins the refresh backoff to the case's {@code refreshBackoffSeconds}, and the non-recoverable error cache to its
     * longest, 5 seconds.
     */
    private static final class PinnedRandom extends Random {
        private static final int NON_RECOVERABLE_CACHE_BOUND = 5;
        private static final long BACKOFF_MIN_SECONDS = 60;
        private final long backoffSeconds;

        private PinnedRandom(long backoffSeconds) {
            this.backoffSeconds = backoffSeconds;
        }

        @Override
        public int nextInt(int bound) {
            if (bound == NON_RECOVERABLE_CACHE_BOUND) {
                return bound - 1;
            }
            int offset = (int) (backoffSeconds - BACKOFF_MIN_SECONDS);
            assertThat(offset).as("the pinned refresh backoff is in range").isBetween(0, bound - 1);
            return offset;
        }
    }
}
