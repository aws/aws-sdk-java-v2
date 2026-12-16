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

package software.amazon.awssdk.protocol.tests;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.cbor.CBORFactory;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import io.reactivex.Flowable;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.reactivestreams.Publisher;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.eventstream.EventStreamResponseHandler;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.core.SdkPojo;
import software.amazon.awssdk.core.protocol.MarshallingType;
import software.amazon.awssdk.core.util.SdkAutoConstructList;
import software.amazon.awssdk.core.util.SdkAutoConstructMap;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.eventstream.MessageDecoder;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.rpcv2cborcorpustests.RpcV2CborCorpusTestsAsyncClient;
import software.amazon.awssdk.utils.StringUtils;
import software.amazon.awssdk.utils.builder.SdkBuilder;

/**
 * Runs the client-side {@code smithy.test#eventStreamTests} cases for the rpcv2Cbor protocol.
 *
 * <p>The cases are read from {@code smithy-rpc-v2-cbor-corpus.json}, the C2J version of the Smithy rpcv2Cbor event
 * stream protocol tests, and run against the client generated from {@code codegen-resources/rpcv2cbor-eventstream}.
 */
@WireMockTest
public class SmithyRpcV2CborEventStreamProtocolTest {
    private static final ObjectMapper JSON =
        new ObjectMapper().enable(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final ObjectMapper CBOR = new ObjectMapper(new CBORFactory());
    private static final String EVENT_STREAM_MEDIA_TYPE = "application/vnd.amazon.eventstream";
    private static final String MODEL_PACKAGE = "software.amazon.awssdk.services.rpcv2cborcorpustests.model.";

    private static final Map<String, String> UNSUPPORTED = Collections.singletonMap(
        "RpcV2CborEventStreamResponseArbitraryPrecision",
        "bigInteger members are not supported in C2J models");

    private RpcV2CborCorpusTestsAsyncClient client;

    @BeforeEach
    void setup(WireMockRuntimeInfo info) {
        client = RpcV2CborCorpusTestsAsyncClient.builder()
                                                .endpointOverride(URI.create("http://localhost:" + info.getHttpPort()))
                                                .region(Region.US_WEST_2)
                                                .credentialsProvider(StaticCredentialsProvider.create(
                                                    AwsBasicCredentials.create("akid", "skid")))
                                                // Protocol tests assert wire behavior of a single attempt.
                                                .overrideConfiguration(o -> o.retryStrategy(AwsRetryStrategy.doNotRetry()))
                                                .build();
    }

    static Stream<Arguments> cases() throws Exception {
        try (InputStream in = SmithyRpcV2CborEventStreamProtocolTest.class
            .getResourceAsStream("smithy-rpc-v2-cbor-corpus.json")) {
            JsonNode root = JSON.readTree(in);
            return StreamSupport.stream(root.get("testCases").spliterator(), false)
                                .map(c -> Arguments.of(c.get("id").asText(), c));
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void eventStreamTest(String id, JsonNode testCase) throws Exception {
        assumeFalse(UNSUPPORTED.containsKey(id), () -> UNSUPPORTED.get(id));

        String operation = testCase.get("operationName").asText();
        List<JsonNode> requestEvents = events(testCase, "request");
        List<JsonNode> responseEvents = events(testCase, "response");

        stubResponse(operation, testCase, responseEvents);

        Method method = clientMethod(operation);
        Object request = buildPojo(MODEL_PACKAGE + operation + "Request", testCase.get("initialRequestParams"));
        List<Object> received = Collections.synchronizedList(new ArrayList<>());
        Object[] initialResponse = new Object[1];

        List<Object> args = new ArrayList<>();
        args.add(request);
        for (Class<?> type : method.getParameterTypes()) {
            if (Publisher.class.isAssignableFrom(type)) {
                args.add(Flowable.fromIterable(requestEventObjects(requestEvents)));
            } else if (EventStreamResponseHandler.class.isAssignableFrom(type)) {
                args.add(responseHandler(type, received, initialResponse));
            }
        }

        Throwable failure = null;
        Object result = null;
        try {
            result = ((CompletableFuture<?>) method.invoke(client, args.toArray())).get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            failure = e.getCause();
        }

        assertExpectation(testCase, failure);
        if (initialResponse[0] == null && result != null) {
            initialResponse[0] = result;
        }

        LoggedRequest httpRequest = singleRequest();
        if (testCase.has("initialRequest")) {
            assertInitialRequest(testCase.get("initialRequest"), httpRequest);
        }
        if (!requestEvents.isEmpty()) {
            assertRequestEvents(requestEvents, httpRequest.getBody());
        }
        if (testCase.has("initialResponseParams")) {
            assertThat(initialResponse[0]).as("initial response").isNotNull();
            assertParams("initialResponseParams", testCase.get("initialResponseParams"), pojoToNode((SdkPojo) initialResponse[0]));
        }
        assertReceivedEvents(responseEvents, received);
    }

    private static void assertExpectation(JsonNode testCase, Throwable failure) {
        JsonNode expectedFailure = testCase.path("expectation").get("failure");
        if (expectedFailure == null) {
            if (failure != null) {
                throw new AssertionError("Expected success but the call failed", failure);
            }
            return;
        }
        assertThat(failure).as("expected the call to fail").isNotNull();
        if (expectedFailure.has("errorId")) {
            String errorId = expectedFailure.get("errorId").asText();
            String expected = errorId.substring(errorId.indexOf('#') + 1) + "Exception";
            Throwable cause = failure;
            while (cause.getCause() != null && !cause.getClass().getSimpleName().equals(expected)) {
                cause = cause.getCause();
            }
            assertThat(cause.getClass().getSimpleName()).as("error type").isEqualTo(expected);
        }
    }

    private static void assertInitialRequest(JsonNode expected, LoggedRequest actual) {
        assertThat(actual.getMethod().getName()).as("method").isEqualTo(expected.get("method").asText());
        assertThat(actual.getUrl()).as("uri").isEqualTo(expected.get("uri").asText());
        expected.path("headers").fields().forEachRemaining(
            h -> assertThat(actual.getHeader(h.getKey())).as("header %s", h.getKey()).isEqualTo(h.getValue().asText()));
        expected.path("forbidHeaders").forEach(
            h -> assertThat(actual.containsHeader(h.asText())).as("forbidden header %s", h.asText()).isFalse());
        expected.path("requireHeaders").forEach(
            h -> assertThat(actual.containsHeader(h.asText())).as("required header %s", h.asText()).isTrue());
    }

    private static void assertRequestEvents(List<JsonNode> expected, byte[] body) throws Exception {
        List<Message> actual = new ArrayList<>();
        new MessageDecoder(message -> {
            // SigV4 wraps each event in a signed envelope; the final signed message has no payload.
            if (message.getHeaders().containsKey(":chunk-signature")) {
                if (message.getPayload().length > 0) {
                    actual.add(Message.decode(ByteBuffer.wrap(message.getPayload())));
                }
            } else {
                actual.add(message);
            }
        }).feed(body);
        assertThat(actual).as("number of request events").hasSize(expected.size());
        for (int i = 0; i < expected.size(); i++) {
            JsonNode event = expected.get(i);
            Message message = actual.get(i);
            String label = "request event " + i;
            event.path("headers").fields().forEachRemaining(h -> {
                HeaderValue value = message.getHeaders().get(h.getKey());
                assertThat(value).as("%s header %s", label, h.getKey()).isNotNull();
                assertThat(value).as("%s header %s", label, h.getKey()).isEqualTo(headerValue(h.getValue()));
            });
            event.path("forbidHeaders").forEach(
                h -> assertThat(message.getHeaders()).as("%s forbidden header", label).doesNotContainKey(h.asText()));
            event.path("requireHeaders").forEach(
                h -> assertThat(message.getHeaders()).as("%s required header", label).containsKey(h.asText()));
            assertBody(label, event, message.getPayload());
        }
    }

    private static void assertBody(String label, JsonNode event, byte[] actual) throws Exception {
        byte[] expected = body(event);
        if (expected.length == 0) {
            assertThat(actual).as("%s payload", label).isEmpty();
        } else if (isCbor(event)) {
            assertThat(CBOR.readTree(actual)).as("%s payload", label).isEqualTo(CBOR.readTree(expected));
        } else {
            assertThat(actual).as("%s payload", label).isEqualTo(expected);
        }
    }

    private static void assertReceivedEvents(List<JsonNode> responseEvents, List<Object> received) {
        List<JsonNode> expected = new ArrayList<>();
        for (JsonNode event : responseEvents) {
            String messageType = event.path("headers").path(":message-type").path("string").asText();
            String eventType = event.path("headers").path(":event-type").path("string").asText();
            if ("event".equals(messageType) && !"initial-response".equals(eventType)) {
                expected.add(event.get("params"));
            }
        }
        assertThat(received).as("number of delivered events").hasSize(expected.size());
        for (int i = 0; i < expected.size(); i++) {
            SdkPojo actual = (SdkPojo) received.get(i);
            Map<String, JsonNode> wrapped = Collections.singletonMap(eventType(actual), pojoToNode(actual));
            assertParams("delivered event " + i, expected.get(i), JSON.valueToTree(wrapped));
        }
    }

    private static void assertParams(String path, JsonNode expected, JsonNode actual) {
        if (expected.isObject()) {
            assertThat(actual != null && actual.isObject()).as("%s is a structure", path).isTrue();
            List<String> expectedNames = new ArrayList<>();
            expected.fieldNames().forEachRemaining(expectedNames::add);
            List<String> actualNames = new ArrayList<>();
            actual.fieldNames().forEachRemaining(actualNames::add);
            assertThat(actualNames).as("%s members", path).containsExactlyInAnyOrderElementsOf(expectedNames);
            expected.fields().forEachRemaining(f -> assertParams(path + "." + f.getKey(), f.getValue(), actual.get(f.getKey())));
            return;
        }
        if (expected.isArray()) {
            assertThat(actual != null && actual.isArray()).as("%s is a list", path).isTrue();
            assertThat(actual.size()).as("%s size", path).isEqualTo(expected.size());
            for (int i = 0; i < expected.size(); i++) {
                assertParams(path + "[" + i + "]", expected.get(i), actual.get(i));
            }
            return;
        }
        assertThat(actual).as("%s is set", path).isNotNull();
        if (expected.isNumber()) {
            assertThat(actual.isNumber()).as("%s is a number", path).isTrue();
            assertThat(actual.decimalValue()).as(path).isEqualByComparingTo(number(expected));
        } else {
            assertThat(actual).as(path).isEqualTo(expected);
        }
    }

    private static void stubResponse(String operation, JsonNode testCase, List<JsonNode> responseEvents) {
        JsonNode initialResponse = testCase.get("initialResponse");
        ResponseDefinitionBuilder response = aResponse().withStatus(initialResponse == null ? 200
                                                                                          : initialResponse.get("code").asInt());
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("smithy-protocol", "rpc-v2-cbor");
        boolean streamingOutput = !responseEvents.isEmpty() || hasStreamingOutput(operation);
        headers.put("Content-Type", streamingOutput ? EVENT_STREAM_MEDIA_TYPE : "application/cbor");
        if (initialResponse != null) {
            initialResponse.path("headers").fields().forEachRemaining(h -> headers.put(h.getKey(), h.getValue().asText()));
        }
        headers.forEach(response::withHeader);
        response.withBody(streamingOutput ? encodeEvents(responseEvents) : new byte[] {(byte) 0xa0});
        stubFor(post(anyUrl()).willReturn(response));
    }

    private static boolean hasStreamingOutput(String operation) {
        try {
            Class.forName(MODEL_PACKAGE + operation + "ResponseHandler");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private static byte[] encodeEvents(List<JsonNode> events) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (JsonNode event : events) {
            Map<String, HeaderValue> headers = new LinkedHashMap<>();
            event.path("headers").fields().forEachRemaining(h -> headers.put(h.getKey(), headerValue(h.getValue())));
            // requireHeaders asserts presence without fixing a value.
            event.path("requireHeaders").forEach(
                h -> headers.putIfAbsent(h.asText(), HeaderValue.fromString("value of " + h.asText())));
            ByteBuffer buffer = new Message(headers, body(event)).toByteBuffer();
            out.write(buffer.array(), buffer.arrayOffset() + buffer.position(), buffer.remaining());
        }
        return out.toByteArray();
    }

    private static HeaderValue headerValue(JsonNode node) {
        Map.Entry<String, JsonNode> typed = node.fields().next();
        JsonNode v = typed.getValue();
        switch (typed.getKey()) {
            case "string": return HeaderValue.fromString(v.asText());
            case "boolean": return HeaderValue.fromBoolean(v.asBoolean());
            case "byte": return HeaderValue.fromByte((byte) v.asInt());
            case "short": return HeaderValue.fromShort((short) v.asInt());
            case "integer": return HeaderValue.fromInteger(v.asInt());
            case "long": return HeaderValue.fromLong(v.asLong());
            case "blob": return HeaderValue.fromByteArray(Base64.getDecoder().decode(v.asText()));
            case "timestamp":
                return HeaderValue.fromTimestamp(v.isNumber() ? Instant.ofEpochMilli(number(v).movePointRight(3).longValueExact())
                                                              : Instant.parse(v.asText()));
            default: throw new IllegalArgumentException("Unknown header type " + typed.getKey());
        }
    }

    private static byte[] body(JsonNode event) {
        String body = event.path("body").asText("");
        if (body.isEmpty()) {
            return new byte[0];
        }
        return isCbor(event) ? Base64.getDecoder().decode(body) : body.getBytes(StandardCharsets.UTF_8);
    }

    private static boolean isCbor(JsonNode event) {
        return "application/cbor".equals(event.path("bodyMediaType").asText());
    }

    private static List<JsonNode> events(JsonNode testCase, String type) {
        List<JsonNode> out = new ArrayList<>();
        testCase.path("events").forEach(e -> {
            if (type.equals(e.get("type").asText())) {
                out.add(e);
            }
        });
        return out;
    }

    private static LoggedRequest singleRequest() {
        List<LoggedRequest> requests = findAll(anyRequestedFor(anyUrl()));
        assertThat(requests).as("HTTP requests").hasSize(1);
        return requests.get(0);
    }

    private static Method clientMethod(String operation) {
        String name = StringUtils.uncapitalize(operation);
        for (Method m : RpcV2CborCorpusTestsAsyncClient.class.getMethods()) {
            Class<?>[] types = m.getParameterTypes();
            if (m.getName().equals(name) && types.length > 0
                && types[0].getSimpleName().equals(operation + "Request")
                && Stream.of(types).skip(1).allMatch(t -> Publisher.class.isAssignableFrom(t)
                                                          || EventStreamResponseHandler.class.isAssignableFrom(t))) {
                return m;
            }
        }
        throw new IllegalStateException("No client method for " + operation);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object responseHandler(Class<?> handlerType, List<Object> received, Object[] initialResponse)
        throws Exception {
        EventStreamResponseHandler.Builder builder =
            (EventStreamResponseHandler.Builder) handlerType.getMethod("builder").invoke(null);
        builder.onResponse(r -> initialResponse[0] = r);
        builder.subscriber(received::add);
        // The builder implementation is package-private; call build() through the public generated interface.
        return handlerType.getMethod("builder").getReturnType().getMethod("build").invoke(builder);
    }

    private static List<Object> requestEventObjects(List<JsonNode> requestEvents) throws Exception {
        List<Object> out = new ArrayList<>();
        for (JsonNode event : requestEvents) {
            JsonNode params = event.get("params");
            if (params == null) {
                continue;
            }
            Map.Entry<String, JsonNode> member = params.fields().next();
            Class<?> union = Class.forName(MODEL_PACKAGE + "RequestEventStream");
            Object builder = union.getMethod(member.getKey() + "Builder").invoke(null);
            populate((SdkPojo) builder, member.getValue());
            out.add(((SdkBuilder<?, ?>) builder).build());
        }
        return out;
    }

    private static Object buildPojo(String className, JsonNode params) throws Exception {
        Object builder = Class.forName(className).getMethod("builder").invoke(null);
        if (params != null) {
            populate((SdkPojo) builder, params);
        }
        return ((SdkBuilder<?, ?>) builder).build();
    }

    private static void populate(SdkPojo builder, JsonNode params) {
        Map<String, SdkField<?>> fields = new HashMap<>();
        builder.sdkFields().forEach(f -> fields.put(f.memberName(), f));
        params.fields().forEachRemaining(p -> {
            SdkField<?> field = fields.get(p.getKey());
            assertThat(field).as("model member %s", p.getKey()).isNotNull();
            field.set(builder, toJava(field, p.getValue()));
        });
    }

    private static Object toJava(SdkField<?> field, JsonNode v) {
        MarshallingType<?> type = field.marshallingType();
        if (type == MarshallingType.STRING) {
            return v.asText();
        } else if (type == MarshallingType.INTEGER) {
            return v.asInt();
        } else if (type == MarshallingType.LONG) {
            return v.asLong();
        } else if (type == MarshallingType.SHORT) {
            return (short) v.asInt();
        } else if (type == MarshallingType.BYTE) {
            return (byte) v.asInt();
        } else if (type == MarshallingType.BOOLEAN) {
            return v.asBoolean();
        } else if (type == MarshallingType.SDK_POJO) {
            SdkPojo nested = field.constructor().get();
            populate(nested, v);
            return ((SdkBuilder<?, ?>) nested).build();
        }
        throw new UnsupportedOperationException("Unsupported input member type " + type + " for " + field.memberName());
    }

    private static JsonNode pojoToNode(SdkPojo pojo) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (SdkField<?> field : pojo.sdkFields()) {
            Object value = field.getValueOrDefault(pojo);
            if (value != null && !(value instanceof SdkAutoConstructList) && !(value instanceof SdkAutoConstructMap)) {
                out.put(field.memberName(), normalize(value));
            }
        }
        return JSON.valueToTree(out);
    }

    private static Object normalize(Object value) {
        if (value instanceof SdkPojo) {
            return pojoToNode((SdkPojo) value);
        } else if (value instanceof SdkBytes) {
            return ((SdkBytes) value).asUtf8String();
        } else if (value instanceof Instant) {
            Instant instant = (Instant) value;
            return BigDecimal.valueOf(instant.getEpochSecond()).add(BigDecimal.valueOf(instant.getNano(), 9));
        } else if (value instanceof Map) {
            Map<Object, Object> out = new LinkedHashMap<>();
            ((Map<?, ?>) value).forEach((k, v) -> out.put(k, normalize(v)));
            return out;
        } else if (value instanceof Collection) {
            List<Object> out = new ArrayList<>();
            ((Collection<?>) value).forEach(v -> out.add(normalize(v)));
            return out;
        }
        return value;
    }

    private static String eventType(Object event) {
        try {
            return event.getClass().getMethod("sdkEventType").invoke(event).toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static BigDecimal number(JsonNode n) {
        return n.decimalValue();
    }
}
