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

package software.amazon.awssdk.protocol.tests.clockskew;

import static org.assertj.core.api.Assertions.assertThat;

import io.reactivex.Flowable;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.SdkGlobalTime;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.internal.SdkInternalTestAdvancedClientOption;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.ExecutableHttpRequest;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.http.async.AsyncExecuteRequest;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.http.internal.ResponseTimingHttpRequest;
import software.amazon.awssdk.protocols.jsoncore.JsonNode;
import software.amazon.awssdk.protocols.jsoncore.JsonNodeParser;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.retries.api.BackoffStrategy;
import software.amazon.awssdk.retries.api.RetryStrategy;
import software.amazon.awssdk.services.protocoljsonrpc.ProtocolJsonRpcAsyncClient;
import software.amazon.awssdk.services.protocoljsonrpc.ProtocolJsonRpcClient;
import software.amazon.awssdk.services.protocoljsonrpc.model.AllTypesResponse;
import software.amazon.awssdk.utils.DateUtils;

@SuppressWarnings("deprecation")
public class ClockSkewConformanceTest {
    private static final String RESOURCE =
        "/software/amazon/awssdk/protocol/tests/clockskew/clock-skew-test-cases.json";
    private static final URI ENDPOINT = URI.create("https://clock-skew.test");
    private static final String SUCCESS_BODY = "{\"StringMember\":\"foo\"}";
    private static final String ERROR_BODY = "{}";
    private static final Duration RESPONSE_COMPLETION_DELAY = Duration.ofSeconds(30);
    private static final DateTimeFormatter SIGNING_TIME_FORMATTER =
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    @ParameterizedTest(name = "{0} [{1}]")
    @MethodSource("conformanceCases")
    public void clockSkewBehaviorMatchesSep(String description, ClientMode mode, ClockSkewCase testCase) {
        int initialGlobalTimeOffset = SdkGlobalTime.getGlobalTimeOffset();

        runCase(mode, testCase, initialGlobalTimeOffset);

        assertThat(SdkGlobalTime.getGlobalTimeOffset()).isEqualTo(initialGlobalTimeOffset);
    }

    public static Stream<Arguments> conformanceCases() {
        return loadCases().stream()
                          .flatMap(testCase -> Stream.of(ClientMode.SYNC, ClientMode.ASYNC)
                                                     .map(mode -> Arguments.of(testCase.description, mode, testCase)));
    }

    private void runCase(ClientMode mode, ClockSkewCase testCase, int initialGlobalTimeOffset) {
        MutableClock clock = new MutableClock(testCase.operations.get(0).attempts.get(0).clientTimeAtSend);
        ScriptedTransport transport = new ScriptedTransport(clock);
        int maxAttempts = maxAttempts(testCase);

        if (mode == ClientMode.SYNC) {
            try (ProtocolJsonRpcClient client = newSyncClient(clock, transport, maxAttempts)) {
                runOperations(testCase, transport, clock, client::allTypes, initialGlobalTimeOffset);
            }
        } else {
            try (ProtocolJsonRpcAsyncClient client = newAsyncClient(clock, transport, maxAttempts)) {
                runOperations(testCase, transport, clock, () -> client.allTypes().join(), initialGlobalTimeOffset);
            }
        }
    }

    private void runOperations(ClockSkewCase testCase,
                               ScriptedTransport transport,
                               MutableClock clock,
                               OperationCall operationCall,
                               int initialGlobalTimeOffset) {
        long expectedInitialSkew = testCase.operations.get(0).initialClientSkew;
        seedClientSkew(expectedInitialSkew,
                       initialGlobalTimeOffset,
                       testCase.operations.get(0),
                       transport,
                       clock,
                       operationCall);

        for (Operation operation : testCase.operations) {
            assertThat(operation.initialClientSkew)
                .as("initialClientSkew must match the prior operation's expectedClientSkew")
                .isEqualTo(expectedInitialSkew);

            clock.set(operation.attempts.get(0).clientTimeAtSend);
            transport.enqueue(toScript(operation.attempts));
            InvocationResult result = invoke(operationCall);
            transport.assertHealthyAndDrained();
            assertOutcome(operation, result);

            assertClientSkew(operation, transport, clock, operationCall);
            expectedInitialSkew = operation.expectedClientSkew;
        }
    }

    private void seedClientSkew(long initialClientSkew,
                                int initialGlobalTimeOffset,
                                Operation firstOperation,
                                ScriptedTransport transport,
                                MutableClock clock,
                                OperationCall operationCall) {
        Instant firstSend = firstOperation.attempts.get(0).clientTimeAtSend;
        Instant seedSend = firstSend.minusSeconds(2);
        Instant seedReceive = firstSend.minusSeconds(1);
        Response response = new Response(200,
                                         Collections.singletonMap(
                                             "Date",
                                             DateUtils.formatRfc822Date(seedReceive.plusSeconds(initialClientSkew))),
                                         null);
        transport.enqueue(Collections.singletonList(
            new ScriptedAttempt(seedReceive,
                                seedReceive,
                                seedSend.minusSeconds(initialGlobalTimeOffset),
                                response)));
        clock.set(seedSend);

        InvocationResult result = invoke(operationCall);
        transport.assertHealthyAndDrained();
        assertThat(result.failure).as("hidden skew-seeding operation").isNull();
        assertThat(result.response.stringMember()).as("hidden skew-seeding operation").isEqualTo("foo");
    }

    private void assertClientSkew(Operation operation,
                                  ScriptedTransport transport,
                                  MutableClock clock,
                                  OperationCall operationCall) {
        Instant probeSend = operation.attempts.get(operation.attempts.size() - 1).clientTimeAtReceive.plusSeconds(1);
        Instant probeReceive = probeSend.plusSeconds(1);
        Instant expectedSigningTime = probeSend.plusSeconds(operation.expectedClientSkew);
        Response responseWithoutDate = new Response(200, Collections.emptyMap(), null);

        transport.enqueue(Collections.singletonList(
            new ScriptedAttempt(probeReceive,
                                probeReceive,
                                expectedSigningTime,
                                responseWithoutDate)));
        clock.set(probeSend);

        InvocationResult result = invoke(operationCall);
        transport.assertHealthyAndDrained();
        assertThat(result.failure).as("client-skew probe").isNull();
        assertThat(result.response.stringMember()).as("client-skew probe").isEqualTo("foo");
    }

    private static List<ScriptedAttempt> toScript(List<Attempt> attempts) {
        List<ScriptedAttempt> result = new ArrayList<>();
        for (int i = 0; i < attempts.size(); i++) {
            Attempt attempt = attempts.get(i);
            Instant nextAttemptSend = i + 1 < attempts.size() ? attempts.get(i + 1).clientTimeAtSend : null;
            Instant responseCompletionTime = attempt.clientTimeAtReceive.plus(RESPONSE_COMPLETION_DELAY);
            if (nextAttemptSend != null) {
                assertThat(nextAttemptSend)
                    .as("the next attempt must start when the prior response completes")
                    .isEqualTo(responseCompletionTime);
            }
            result.add(new ScriptedAttempt(attempt.clientTimeAtReceive,
                                           responseCompletionTime,
                                           attempt.expectedSigningTime,
                                           attempt.response));
        }
        return result;
    }

    private static InvocationResult invoke(OperationCall call) {
        try {
            return InvocationResult.success(call.call());
        } catch (Throwable failure) {
            return InvocationResult.failure(failure);
        }
    }

    private static void assertOutcome(Operation operation, InvocationResult result) {
        if ("success".equals(operation.expectedOutcome)) {
            assertThat(result.failure).isNull();
            assertThat(result.response.stringMember()).isEqualTo("foo");
        } else {
            assertThat(result.failure)
                .isInstanceOfAny(SdkException.class, CompletionException.class);
        }
    }

    private static ProtocolJsonRpcClient newSyncClient(MutableClock clock,
                                                        ScriptedTransport transport,
                                                        int maxAttempts) {
        return ProtocolJsonRpcClient.builder()
                                    .credentialsProvider(StaticCredentialsProvider.create(
                                        AwsBasicCredentials.create("akid", "secret")))
                                    .region(Region.US_EAST_1)
                                    .endpointOverride(ENDPOINT)
                                    .httpClient(new ScriptedSyncHttpClient(transport))
                                    .overrideConfiguration(c -> c
                                        .putAdvancedOption(SdkInternalTestAdvancedClientOption.CLIENT_CLOCK, clock)
                                        .retryStrategy(retryStrategy(maxAttempts)))
                                    .build();
    }

    private static ProtocolJsonRpcAsyncClient newAsyncClient(MutableClock clock,
                                                              ScriptedTransport transport,
                                                              int maxAttempts) {
        return ProtocolJsonRpcAsyncClient.builder()
                                         .credentialsProvider(StaticCredentialsProvider.create(
                                             AwsBasicCredentials.create("akid", "secret")))
                                         .region(Region.US_EAST_1)
                                         .endpointOverride(ENDPOINT)
                                         .httpClient(new ScriptedAsyncHttpClient(transport))
                                         .overrideConfiguration(c -> c
                                             .putAdvancedOption(SdkInternalTestAdvancedClientOption.CLIENT_CLOCK, clock)
                                             .retryStrategy(retryStrategy(maxAttempts)))
                                         .build();
    }

    private static RetryStrategy retryStrategy(int maxAttempts) {
        return AwsRetryStrategy.standardRetryStrategy()
                               .toBuilder()
                               .backoffStrategy(BackoffStrategy.retryImmediately())
                               .maxAttempts(maxAttempts)
                               .build();
    }

    private static int maxAttempts(ClockSkewCase testCase) {
        Integer configured = null;
        for (Operation operation : testCase.operations) {
            if (operation.maxAttempts != null) {
                if (configured != null) {
                    assertThat(operation.maxAttempts)
                        .as("All operations in one top-level case must use the same maxAttempts")
                        .isEqualTo(configured);
                }
                configured = operation.maxAttempts;
            }
        }
        return configured == null ? 2 : configured;
    }

    private static List<ClockSkewCase> loadCases() {
        InputStream resource = ClockSkewConformanceTest.class.getResourceAsStream(RESOURCE);
        assertThat(resource).as("clock-skew conformance fixture").isNotNull();
        try (InputStream input = resource) {
            JsonNode root = JsonNodeParser.create().parse(input);
            List<ClockSkewCase> result = new ArrayList<>();
            for (JsonNode test : required(root, "tests").asArray()) {
                result.add(parseTestCase(test));
            }
            return result;
        } catch (Exception e) {
            throw new IllegalStateException("Unable to load " + RESOURCE, e);
        }
    }

    private static ClockSkewCase parseTestCase(JsonNode node) {
        List<Operation> operations = new ArrayList<>();
        for (JsonNode operation : required(node, "operations").asArray()) {
            operations.add(parseOperation(operation));
        }
        return new ClockSkewCase(required(node, "description").asString(), operations);
    }

    private static Operation parseOperation(JsonNode node) {
        List<Attempt> attempts = new ArrayList<>();
        for (JsonNode attempt : required(node, "attempts").asArray()) {
            attempts.add(parseAttempt(attempt));
        }
        Integer maxAttempts = node.field("maxAttempts")
                                  .map(value -> Integer.valueOf(value.asNumber()))
                                  .orElse(null);
        return new Operation(Long.parseLong(required(node, "initialClientSkew").asNumber()),
                             maxAttempts,
                             attempts,
                             Long.parseLong(required(node, "expectedClientSkew").asNumber()),
                             required(node, "expectedOutcome").asString());
    }

    private static Attempt parseAttempt(JsonNode node) {
        return new Attempt(Instant.parse(required(node, "clientTimeAtSend").asString()),
                           Instant.parse(required(node, "clientTimeAtReceive").asString()),
                           Instant.parse(required(node, "expectedSigningTime").asString()),
                           parseResponse(required(node, "response")));
    }

    private static Response parseResponse(JsonNode node) {
        Map<String, JsonNode> headerNodes = required(node, "headers").asObject();
        Map<String, String> headers = new java.util.LinkedHashMap<>();
        headerNodes.forEach((name, value) -> headers.put(name, value.asString()));
        return new Response(Integer.parseInt(required(node, "statusCode").asNumber()),
                            headers,
                            node.field("errorCode").map(JsonNode::asString).orElse(null));
    }

    private static JsonNode required(JsonNode node, String field) {
        return node.field(field)
                   .orElseThrow(() -> new IllegalArgumentException("Missing required field: " + field));
    }

    private enum ClientMode {
        SYNC,
        ASYNC
    }

    @FunctionalInterface
    private interface OperationCall {
        AllTypesResponse call();
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> currentTime;
        private final ZoneId zone;

        private MutableClock(Instant initialTime) {
            this(new AtomicReference<>(initialTime), ZoneOffset.UTC);
        }

        private MutableClock(AtomicReference<Instant> currentTime, ZoneId zone) {
            this.currentTime = currentTime;
            this.zone = zone;
        }

        private void set(Instant time) {
            currentTime.set(time);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(currentTime, zone);
        }

        @Override
        public Instant instant() {
            return currentTime.get();
        }
    }

    private static final class ScriptedTransport {
        private final MutableClock clock;
        private final Deque<ScriptedAttempt> attempts = new ArrayDeque<>();
        private AssertionError failure;

        private ScriptedTransport(MutableClock clock) {
            this.clock = clock;
        }

        private synchronized void enqueue(List<ScriptedAttempt> scriptedAttempts) {
            assertHealthyAndDrained();
            attempts.addAll(scriptedAttempts);
        }

        private synchronized ScriptedAttempt beginAttempt(SdkHttpRequest request) {
            if (attempts.isEmpty()) {
                AssertionError error = new AssertionError("Received an unexpected HTTP request");
                failure = error;
                throw error;
            }

            ScriptedAttempt attempt = attempts.removeFirst();
            try {
                String actualSigningTime = request.firstMatchingHeader("X-Amz-Date").orElse(null);
                assertThat(actualSigningTime)
                    .as("X-Amz-Date")
                    .isEqualTo(SIGNING_TIME_FORMATTER.format(attempt.expectedSigningTime));
                return attempt;
            } catch (AssertionError error) {
                failure = error;
                throw error;
            }
        }

        private void receiveHeaders(ScriptedAttempt attempt) {
            clock.set(attempt.clientTimeAtReceive);
        }

        private void completeResponse(ScriptedAttempt attempt) {
            clock.set(attempt.responseCompletionTime);
        }

        private synchronized void recordFailure(Throwable throwable) {
            if (failure == null) {
                failure = new AssertionError("Scripted HTTP client failed", throwable);
            }
        }

        private synchronized void assertHealthyAndDrained() {
            if (failure != null) {
                throw failure;
            }
            assertThat(attempts).as("unconsumed scripted HTTP attempts").isEmpty();
        }
    }

    private static final class ScriptedSyncHttpClient implements SdkHttpClient {
        private final ScriptedTransport transport;

        private ScriptedSyncHttpClient(ScriptedTransport transport) {
            this.transport = transport;
        }

        @Override
        public ExecutableHttpRequest prepareRequest(HttpExecuteRequest request) {
            return new ScriptedExecutableRequest(transport, request);
        }

        @Override
        public void close() {
        }
    }

    private static final class ScriptedExecutableRequest implements ResponseTimingHttpRequest {
        private final ScriptedTransport transport;
        private final HttpExecuteRequest request;
        private Runnable responseHeadersReceivedCallback;

        private ScriptedExecutableRequest(ScriptedTransport transport, HttpExecuteRequest request) {
            this.transport = transport;
            this.request = request;
        }

        @Override
        public void responseHeadersReceivedCallback(Runnable callback) {
            this.responseHeadersReceivedCallback = callback;
        }

        @Override
        public HttpExecuteResponse call() {
            ScriptedAttempt attempt = transport.beginAttempt(request.httpRequest());
            transport.receiveHeaders(attempt);
            assertThat(responseHeadersReceivedCallback).as("response-headers-received callback").isNotNull();
            responseHeadersReceivedCallback.run();
            HttpExecuteResponse response =
                HttpExecuteResponse.builder()
                                   .response(attempt.response.toSdkResponse())
                                   .responseBody(AbortableInputStream.create(
                                       new ByteArrayInputStream(attempt.response.body())))
                                   .build();
            transport.completeResponse(attempt);
            return response;
        }

        @Override
        public void abort() {
        }
    }

    private static final class ScriptedAsyncHttpClient implements SdkAsyncHttpClient {
        private final ScriptedTransport transport;

        private ScriptedAsyncHttpClient(ScriptedTransport transport) {
            this.transport = transport;
        }

        @Override
        public CompletableFuture<Void> execute(AsyncExecuteRequest request) {
            try {
                ScriptedAttempt attempt = transport.beginAttempt(request.request());
                transport.receiveHeaders(attempt);
                request.responseHandler().onHeaders(attempt.response.toSdkResponse());
                transport.completeResponse(attempt);
                request.responseHandler().onStream(Flowable.just(ByteBuffer.wrap(attempt.response.body())));
                return CompletableFuture.completedFuture(null);
            } catch (Throwable failure) {
                transport.recordFailure(failure);
                request.responseHandler().onError(failure);
                CompletableFuture<Void> result = new CompletableFuture<>();
                result.completeExceptionally(failure);
                return result;
            }
        }

        @Override
        public void close() {
        }
    }

    private static final class ClockSkewCase {
        private final String description;
        private final List<Operation> operations;

        private ClockSkewCase(String description, List<Operation> operations) {
            this.description = description;
            this.operations = operations;
        }
    }

    private static final class Operation {
        private final long initialClientSkew;
        private final Integer maxAttempts;
        private final List<Attempt> attempts;
        private final long expectedClientSkew;
        private final String expectedOutcome;

        private Operation(long initialClientSkew,
                          Integer maxAttempts,
                          List<Attempt> attempts,
                          long expectedClientSkew,
                          String expectedOutcome) {
            this.initialClientSkew = initialClientSkew;
            this.maxAttempts = maxAttempts;
            this.attempts = attempts;
            this.expectedClientSkew = expectedClientSkew;
            this.expectedOutcome = expectedOutcome;
        }
    }

    private static final class Attempt {
        private final Instant clientTimeAtSend;
        private final Instant clientTimeAtReceive;
        private final Instant expectedSigningTime;
        private final Response response;

        private Attempt(Instant clientTimeAtSend,
                        Instant clientTimeAtReceive,
                        Instant expectedSigningTime,
                        Response response) {
            this.clientTimeAtSend = clientTimeAtSend;
            this.clientTimeAtReceive = clientTimeAtReceive;
            this.expectedSigningTime = expectedSigningTime;
            this.response = response;
        }
    }

    private static final class ScriptedAttempt {
        private final Instant clientTimeAtReceive;
        private final Instant responseCompletionTime;
        private final Instant expectedSigningTime;
        private final Response response;

        private ScriptedAttempt(Instant clientTimeAtReceive,
                                Instant responseCompletionTime,
                                Instant expectedSigningTime,
                                Response response) {
            this.clientTimeAtReceive = clientTimeAtReceive;
            this.responseCompletionTime = responseCompletionTime;
            this.expectedSigningTime = expectedSigningTime;
            this.response = response;
        }
    }

    private static final class Response {
        private final int statusCode;
        private final Map<String, String> headers;
        private final String errorCode;

        private Response(int statusCode, Map<String, String> headers, String errorCode) {
            this.statusCode = statusCode;
            this.headers = headers;
            this.errorCode = errorCode;
        }

        private SdkHttpResponse toSdkResponse() {
            SdkHttpResponse.Builder builder = SdkHttpResponse.builder().statusCode(statusCode);
            headers.forEach(builder::putHeader);
            builder.putHeader("Content-Type", "application/x-amz-json-1.1");
            if (errorCode != null) {
                builder.putHeader("x-amzn-ErrorType", errorCode);
            }
            return builder.build();
        }

        private byte[] body() {
            String body = statusCode >= 200 && statusCode < 300 ? SUCCESS_BODY : ERROR_BODY;
            return body.getBytes(StandardCharsets.UTF_8);
        }
    }

    private static final class InvocationResult {
        private final AllTypesResponse response;
        private final Throwable failure;

        private InvocationResult(AllTypesResponse response, Throwable failure) {
            this.response = response;
            this.failure = failure;
        }

        private static InvocationResult success(AllTypesResponse response) {
            return new InvocationResult(response, null);
        }

        private static InvocationResult failure(Throwable failure) {
            return new InvocationResult(null, failure);
        }
    }
}
