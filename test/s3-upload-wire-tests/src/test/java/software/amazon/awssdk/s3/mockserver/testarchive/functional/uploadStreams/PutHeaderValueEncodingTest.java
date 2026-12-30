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

package software.amazon.awssdk.s3.mockserver.testarchive.functional.uploadStreams;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.HttpClient;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.HeaderOctets;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.copy.CopyMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.StoredObject;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.sigv4.SigV4Verifier;
import software.amazon.awssdk.s3.mockserver.testarchive.Dimension;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.CharacterClass;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.MetadataDirective;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

public class PutHeaderValueEncodingTest extends S3TestBase {

    private static final String KEY = "upload-streams/header-values";
    private static final String SOURCE_KEY = "upload-streams/header-values-source";
    private static final StoredObject SOURCE = StoredObject.singlePutCrc32(1024);
    private static final int SIZE = 1024;
    private static final String METADATA_KEY = "probe";
    private static final String METADATA_HEADER = "x-amz-meta-" + METADATA_KEY;
    private static final String REDIRECT_HEADER = "x-amz-website-redirect-location";

    private static final List<String> HEADERS = Collections.unmodifiableList(Arrays.asList(METADATA_HEADER,
            "Content-Type", "Content-Disposition", "Content-Language", "Content-Encoding", "Cache-Control",
            REDIRECT_HEADER));

    enum Operation {
        PUT_OBJECT("putObject"),
        CREATE_MULTIPART_UPLOAD("createMultipartUpload"),
        COPY_OBJECT_REPLACE("copyObjectReplace");

        private final String label;

        Operation(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    private static final Dimension<Operation> OPERATIONS = Dimension.of("op", Operation::label,
            Arrays.asList(Operation.values()));
    private static final Dimension<Operation> UNCHUNKED_OPERATIONS = Dimension.of("op", Operation::label,
            Arrays.asList(Operation.CREATE_MULTIPART_UPLOAD, Operation.COPY_OBJECT_REPLACE));

    private static final String EXPECTED_BUCKET_OWNER = "111122223333";
    private static final List<String> NON_ASCII = Collections.unmodifiableList(Arrays.asList("latin1", "nbsp", "cjk",
            "emoji", "nfd"));

    static Stream<Arguments> valuesEveryClientCarries() {
        List<CharacterClass> values = new ArrayList<>(CharacterClass.printableAsciiHeaderValues());
        values.add(otherValue("tab"));
        return Sweep.clients()
                .feature(HttpClientFeature.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(OPERATIONS)
                .with(CharacterClass.dimension("value", values))
                .arguments();
    }

    static Stream<Arguments> edgeSpacesOnClientsThatTrim() {
        Stream<Arguments> trimEachValue = Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.Apache.class, HttpClientFeature.Apache5.class,
                        HttpClientFeature.AwsCrt.class, HttpClientFeature.AwsCrtAsync.class,
                        HttpClientFeature.CrtCreate.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(OPERATIONS)
                .with(CharacterClass.dimension("value", otherValues("edge-spaces")))
                .arguments();
        Stream<Arguments> urlConnectionUnchunked = Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.UrlConnection.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(UNCHUNKED_OPERATIONS)
                .with(CharacterClass.dimension("value", otherValues("edge-spaces")))
                .arguments();
        return Stream.concat(trimEachValue, urlConnectionUnchunked);
    }

    static Stream<Arguments> nonAsciiOnUtf8Clients() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.UrlConnection.class, HttpClientFeature.AwsCrt.class,
                        HttpClientFeature.AwsCrtAsync.class, HttpClientFeature.CrtCreate.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(OPERATIONS)
                .with(CharacterClass.dimension("value", otherValues(NON_ASCII.toArray(new String[0]))))
                .arguments();
    }

    static Stream<Arguments> controlOrEdgeSpaceOnRefusingClients() {
        Stream<Arguments> netty = Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.NettyNio.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(OPERATIONS)
                .with(CharacterClass.dimension("value", otherValues("edge-spaces", "cr", "lf", "c0-u0001", "del")))
                .arguments();
        Stream<Arguments> crt = Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.AwsCrt.class, HttpClientFeature.AwsCrtAsync.class,
                        HttpClientFeature.CrtCreate.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(OPERATIONS)
                .with(CharacterClass.dimension("value", otherValues("cr", "lf", "c0-u0001", "del")))
                .arguments();
        Stream<Arguments> urlConnection = Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.UrlConnection.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(OPERATIONS)
                .with(CharacterClass.dimension("value", otherValues("lf")))
                .arguments();
        return Stream.concat(Stream.concat(netty, crt), urlConnection);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("valuesEveryClientCarries")
    void writeRequest_valuesEveryClientCarries_arriveAsGivenAndSigned(ClientConfig config, Operation op,
                                                                      CharacterClass value) throws Exception {
        ConfiguredClient c = client(config);
        write(c, op, value.value());
        assertArrived(c, op, value.value(), HeaderOctets::utf8, SigV4Verifier.Outcome.VERIFIED);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("edgeSpacesOnClientsThatTrim")
    void writeRequest_edgeSpacesOnClientsThatTrim_arriveTrimmedAndSigned(ClientConfig config, Operation op,
                                                                        CharacterClass value) throws Exception {
        ConfiguredClient c = client(config);
        write(c, op, value.value());
        assertArrived(c, op, value.value(), HeaderOctets::utf8, SigV4Verifier.Outcome.VERIFIED);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("nonAsciiOnUtf8Clients")
    void writeRequest_nonAsciiOnUtf8Clients_arriveAsUtf8AndSigned(ClientConfig config, Operation op,
                                                                  CharacterClass value) throws Exception {
        ConfiguredClient c = client(config);
        if (c.value(HttpClientFeature.class) == HttpClient.Type.URL_CONNECTION) {
            assumeThat(fileEncodingIsUtf8())
                    .as(() -> "UrlConnection writes header bytes in file.encoding, here " + System.getProperty("file.encoding"))
                    .isTrue();
        }
        write(c, op, value.value());
        assertArrived(c, op, value.value(), HeaderOctets::utf8, SigV4Verifier.Outcome.VERIFIED);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("controlOrEdgeSpaceOnRefusingClients")
    void writeRequest_controlOrEdgeSpaceOnRefusingClients_isRefusedBeforeSending(ClientConfig config, Operation op,
                                                                                CharacterClass value) throws Exception {
        ConfiguredClient c = client(config);
        if (mockTransportRun()) {
            write(c, op, value.value());
            assertArrived(c, op, value.value(), HeaderOctets::utf8, SigV4Verifier.Outcome.VERIFIED);
            return;
        }
        Throwable refused = writeExpectingRefusal(c, op, value.value());
        assertThat(messages(refused)).as(() -> "the client's refusal of " + CharacterClass.escaped(value.value()))
                .anyMatch(refusal(c).asPredicate());
        assertNothingCarriedTheValue(c, op);
    }

    private static Map<String, String> headerValues(String value) {
        Map<String, String> headers = new LinkedHashMap<>();
        for (String name : HEADERS) {
            headers.put(name, name.equals(REDIRECT_HEADER) ? "/" + value : value);
        }
        return headers;
    }

    private void write(ConfiguredClient c, Operation op, String value) throws Exception {
        Map<String, String> h = headerValues(value);
        Map<String, String> metadata = Collections.singletonMap(METADATA_KEY, h.get(METADATA_HEADER));
        switch (op) {
            case PUT_OBJECT: {
                PutMpuMockResponders.registerAll(mockServer());
                Payload payload = payload(SIZE);
                PutObjectRequest request = PutObjectRequest.builder().bucket(bucket()).key(KEY)
                        .expectedBucketOwner(EXPECTED_BUCKET_OWNER).metadata(metadata)
                        .contentType(h.get("Content-Type")).contentDisposition(h.get("Content-Disposition"))
                        .contentLanguage(h.get("Content-Language")).contentEncoding(h.get("Content-Encoding"))
                        .cacheControl(h.get("Cache-Control")).websiteRedirectLocation(h.get(REDIRECT_HEADER)).build();
                if (c.asyncClient() == null) {
                    c.client().putObject(request, RequestBody.fromBytes(payload.toByteArray()));
                } else {
                    FutureWait.await(c.asyncClient().putObject(request, AsyncRequestBody.fromBytes(payload.toByteArray())));
                }
                return;
            }
            case CREATE_MULTIPART_UPLOAD: {
                PutMpuMockResponders.registerMultipartUpload(mockServer());
                CreateMultipartUploadRequest request = CreateMultipartUploadRequest.builder().bucket(bucket()).key(KEY)
                        .expectedBucketOwner(EXPECTED_BUCKET_OWNER).metadata(metadata).contentType(h.get("Content-Type"))
                        .contentDisposition(h.get("Content-Disposition")).contentLanguage(h.get("Content-Language"))
                        .contentEncoding(h.get("Content-Encoding")).cacheControl(h.get("Cache-Control"))
                        .websiteRedirectLocation(h.get(REDIRECT_HEADER)).build();
                if (c.asyncClient() == null) {
                    c.client().createMultipartUpload(request);
                } else {
                    FutureWait.await(c.asyncClient().createMultipartUpload(request));
                }
                return;
            }
            case COPY_OBJECT_REPLACE: {
                CopyMockResponders.register(mockServer(), SOURCE_KEY, SOURCE);
                CopyObjectRequest request = CopyObjectRequest.builder().sourceBucket(bucket()).sourceKey(SOURCE_KEY)
                        .destinationBucket(bucket()).destinationKey(KEY).expectedBucketOwner(EXPECTED_BUCKET_OWNER)
                        .expectedSourceBucketOwner(EXPECTED_BUCKET_OWNER).metadataDirective(MetadataDirective.REPLACE)
                        .metadata(metadata).contentType(h.get("Content-Type"))
                        .contentDisposition(h.get("Content-Disposition")).contentLanguage(h.get("Content-Language"))
                        .contentEncoding(h.get("Content-Encoding")).cacheControl(h.get("Cache-Control"))
                        .websiteRedirectLocation(h.get(REDIRECT_HEADER)).build();
                if (c.asyncClient() == null) {
                    c.client().copyObject(request);
                } else {
                    FutureWait.await(c.asyncClient().copyObject(request));
                }
                return;
            }
            default:
                throw new IllegalArgumentException("not a write operation: " + op);
        }
    }

    private Throwable writeExpectingRefusal(ConfiguredClient c, Operation op, String value) {
        try {
            write(c, op, value);
        } catch (ExecutionException e) {
            return e.getCause();
        } catch (Exception e) {
            return e;
        }
        throw new AssertionError(op.label() + " of " + CharacterClass.escaped(value) + " completed: "
                + mockServer().requests());
    }

    private void assertArrived(ConfiguredClient c, Operation op, String value, UnaryOperator<String> sent,
                               SigV4Verifier.Outcome signature) {
        if (sendsAfterReturning(c)) {
            awaitWireQuiescence();
        }
        CapturedRequest writer = writer(op);
        boolean awsChunked = writer.optionalHeader("x-amz-content-sha256").orElse("").startsWith("STREAMING-");
        Map<String, String> set = headerValues(value);
        SigV4Verifier verifier = SigV4Verifier.of(credentials());
        Map<String, String> signedAsUtf8 = new LinkedHashMap<>();
        set.forEach((name, v) -> signedAsUtf8.put(name, trimOws(HeaderOctets.utf8(v)) + chunkedSuffix(name, awsChunked)));
        if (mockTransportRun()) {
            set.forEach((name, v) -> assertThat(arrived(writer, name))
                    .as(() -> name + " handed to the in-memory transport")
                    .isEqualTo(CharacterClass.escaped(v.trim() + chunkedSuffix(name, awsChunked))));
            assertThat(verifier.verify(writer, signedAsUtf8).outcome()).as("the signature over the values' UTF-8 bytes")
                    .isEqualTo(SigV4Verifier.Outcome.VERIFIED);
        } else {
            boolean oneLine = joinsValuesUntrimmed(c);
            set.forEach((name, v) -> {
                String suffix = chunkedSuffix(name, awsChunked);
                String expected = oneLine ? trimOws(sent.apply(v) + suffix) : trimOws(sent.apply(v)) + suffix;
                assertThat(arrived(writer, name))
                        .as(() -> name + " as it arrived, set to " + CharacterClass.escaped(v)
                                + (suffix.isEmpty() ? "" : ", with the SDK's aws-chunked"))
                        .isEqualTo(CharacterClass.escaped(expected));
            });
            SigV4Verifier.Verdict verdict = verifier.verify(writer);
            assertThat(verdict.outcome()).as(() -> "the signature over the bytes that arrived: " + verdict.detail())
                    .isEqualTo(signature);
            if (signature == SigV4Verifier.Outcome.SIGNATURE_MISMATCH) {
                assertThat(verifier.verify(writer, signedAsUtf8).outcome())
                        .as("the signature over the UTF-8 bytes of the values set").isEqualTo(SigV4Verifier.Outcome.VERIFIED);
            }
        }
        int heads = headsSourceFirst(c, op) ? 1 : 0;
        assertThat(mockServer().requestsMatching(S3RequestFilters.head()))
                .as(heads == 1 ? "the managed CRT copy's HeadObject of the source" : "no HeadObject").hasSize(heads);
        assertTotalRequests(1 + heads);
    }

    private static String chunkedSuffix(String name, boolean awsChunked) {
        return awsChunked && name.equalsIgnoreCase("Content-Encoding") ? ",aws-chunked" : "";
    }

    private static boolean joinsValuesUntrimmed(ConfiguredClient c) {
        return c.value(HttpClientFeature.class) == HttpClient.Type.URL_CONNECTION;
    }

    private static boolean headsSourceFirst(ConfiguredClient c, Operation op) {
        return op == Operation.COPY_OBJECT_REPLACE && c.asyncClient() != null && isManagedCrt(c.asyncClient());
    }

    private void assertNothingCarriedTheValue(ConfiguredClient c, Operation op) {
        if (sendsAfterReturning(c)) {
            awaitWireQuiescence();
        }
        for (CapturedRequest r : mockServer().requests()) {
            assertThat(r.headers().get(METADATA_HEADER)).as(() -> "no request carried " + METADATA_HEADER + ": "
                    + r.method() + " " + r.path()).isNull();
        }
        boolean headsFirst = headsSourceFirst(c, op);
        assertThat(mockServer().requestsMatching(S3RequestFilters.head()))
                .as(headsFirst ? "the managed CRT copy's HeadObject of the source" : "no HeadObject")
                .hasSize(headsFirst ? 1 : 0);
        assertTotalRequests(headsFirst ? 1 : 0);
    }

    private CapturedRequest writer(Operation op) {
        Predicate<CapturedRequest> filter;
        switch (op) {
            case PUT_OBJECT:
                filter = S3RequestFilters.simplePut();
                break;
            case CREATE_MULTIPART_UPLOAD:
                filter = S3RequestFilters.createMultipartUpload();
                break;
            case COPY_OBJECT_REPLACE:
                filter = S3RequestFilters.copyObject();
                break;
            default:
                throw new IllegalArgumentException("not a write operation: " + op);
        }
        List<CapturedRequest> matched = mockServer().requestsMatching(filter);
        assertThat(matched).as(() -> "one " + op.label() + " request").hasSize(1);
        return matched.get(0);
    }

    private static Pattern refusal(ConfiguredClient c) {
        HttpClient.Type type = c.value(HttpClientFeature.class);
        switch (type) {
            case NETTY_NIO:
                return Pattern.compile("a header value contains prohibited character 0x[0-9a-f]+ at index \\d+");
            case AWS_CRT:
            case AWS_CRT_ASYNC:
                return Pattern.compile("AWS_ERROR_HTTP_INVALID_HEADER_VALUE");
            case CRT_CREATE:
                return Pattern.compile("Failed to send the request: Invalid header value");
            case URL_CONNECTION:
                return Pattern.compile("Illegal character\\(s\\) in message header value");
            default:
                throw new IllegalArgumentException("no refusal modelled for " + type);
        }
    }

    private static List<String> messages(Throwable t) {
        List<String> messages = new ArrayList<>();
        for (Throwable cause = t; cause != null && messages.size() < 16; cause = cause.getCause()) {
            messages.add(cause.getClass().getName() + ": " + cause.getMessage());
        }
        return messages;
    }

    private static String arrived(CapturedRequest request, String name) {
        return CharacterClass.escaped(String.join(",", request.headers().getOrDefault(name, Collections.emptyList())));
    }

    private static boolean fileEncodingIsUtf8() {
        String encoding = System.getProperty("file.encoding");
        try {
            return encoding != null && Charset.forName(encoding).equals(StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String trimOws(String octets) {
        int start = 0;
        int end = octets.length();
        while (start < end && (octets.charAt(start) == ' ' || octets.charAt(start) == '\t')) {
            start++;
        }
        while (end > start && (octets.charAt(end - 1) == ' ' || octets.charAt(end - 1) == '\t')) {
            end--;
        }
        return octets.substring(start, end);
    }

    private static List<CharacterClass> otherValues(String... labels) {
        List<CharacterClass> values = new ArrayList<>();
        for (String label : labels) {
            values.add(otherValue(label));
        }
        return values;
    }

    private static CharacterClass otherValue(String label) {
        List<CharacterClass> matched = CharacterClass.otherHeaderValues().stream()
                .filter(v -> v.label().equals(label)).collect(Collectors.toList());
        if (matched.size() != 1) {
            throw new IllegalArgumentException("no single character class labelled " + label);
        }
        return matched.get(0);
    }
}
