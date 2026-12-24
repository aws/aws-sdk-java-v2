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

package software.amazon.awssdk.s3.mockserver.server.helpers.put;

import java.io.ByteArrayOutputStream;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import software.amazon.awssdk.checksums.DefaultChecksumAlgorithm;
import software.amazon.awssdk.checksums.SdkChecksum;
import software.amazon.awssdk.s3.mockserver.server.CapturedBody;
import software.amazon.awssdk.s3.mockserver.server.MockResponder;
import software.amazon.awssdk.s3.mockserver.server.Request;
import software.amazon.awssdk.s3.mockserver.server.RequestMatchers;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.server.helpers.AccessPointRegistry;
import software.amazon.awssdk.s3.mockserver.server.helpers.S3Host;
import software.amazon.awssdk.s3.mockserver.server.helpers.S3ServiceHeader;
import software.amazon.awssdk.utils.http.SdkHttpUtils;

public final class PutMpuMockResponders {

    private static final List<String> CHECKSUM_ALGORITHMS =
            Collections.unmodifiableList(Arrays.asList("crc32", "crc32c", "crc64nvme", "sha1", "sha256"));

    private static final Pattern PART_CHECKSUM = Pattern.compile(
            "<Checksum(CRC32|CRC32C|CRC64NVME|SHA1|SHA256)>([^<]+)</Checksum(?:CRC32|CRC32C|CRC64NVME|SHA1|SHA256)>");
    private static final Pattern PART_ELEMENT = Pattern.compile("<Part>");
    private static final String BAD_DIGEST_ERROR = "<Error><Code>BadDigest</Code>"
            + "<Message>The Content-MD5 or checksum value that you specified did not "
            + "match what the server received.</Message>"
            + "<RequestId>MOCKSERVERMOCKREQID0</RequestId>"
            + "<HostId>aGVpbWRhbGwtbW9jay1pZC0yLXBsYWNlaG9sZGVy</HostId></Error>";
    private static final String DEFAULT_BUCKET = "mockserver-test-1";
    private static final String DEFAULT_REGION = "us-west-2";

    private static final DateTimeFormatter XML_DATE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
                    .withZone(ZoneOffset.UTC);

    private static final String MOCK_INITIATOR_ARN =
            "arn:aws:sts::000000000000:assumed-role/MockServerMock/mockserver-mock";
    private static final String MOCK_INITIATOR_NAME = "MockServerMock/mockserver-mock";

    private static final Pattern UPLOAD_ID_ALPHABET = Pattern.compile("[A-Za-z0-9._-]+");

    private PutMpuMockResponders() {
    }

    public static boolean echoesKey(String key) {
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c < 0x20 || (c >= 0x7F && c <= 0x9F) || c == 0xFFFE || c == 0xFFFF) {
                return false;
            }
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= key.length() || !Character.isLowSurrogate(key.charAt(i + 1))) {
                    return false;
                }
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return false;
            }
        }
        return true;
    }

    public static void registerMultipartUpload(S3Server server) {
        registerMultipartUpload(server, false);
    }

    public static void registerMultipartUpload(S3Server server, boolean versioned) {
        registerMultipartUpload(server, versioned, AccessPointRegistry.EMPTY);
    }

    public static void registerMultipartUpload(S3Server server, boolean versioned,
                                               AccessPointRegistry accessPoints) {
        multipartUploadResponders(versioned, accessPoints).forEach(server::enqueueResponder);
    }

    public static List<MockResponder> uploadResponders(boolean versioned) {
        List<MockResponder> responders = new ArrayList<>(multipartUploadResponders(versioned, AccessPointRegistry.EMPTY));
        responders.add(simplePutResponder(versioned, AccessPointRegistry.EMPTY));
        return Collections.unmodifiableList(new ArrayList<>(responders));
    }

    private static List<MockResponder> multipartUploadResponders(boolean versioned, AccessPointRegistry accessPoints) {
        return Collections.unmodifiableList(Arrays.asList(
                responder(RequestMatchers.method("POST").and(query("uploads")),
                        (request, body) -> accessPoints.refusalOr(request,
                                () -> createMultipartUpload(request, body, versioned, accessPoints))),
                responder(RequestMatchers.method("PUT").and(query("partNumber")).and(query("uploadId"))
                                .and(PutMpuMockResponders::notACopy),
                        (request, body) -> accessPoints.refusalOr(request, () -> uploadPart(request, body, versioned))),
                responder(RequestMatchers.method("POST").and(query("uploadId")),
                        (request, body) -> accessPoints.refusalOr(request,
                                () -> completeMultipartUpload(request, body, versioned, accessPoints))),
                responder(RequestMatchers.method("DELETE").and(query("uploadId")),
                        (request, body) -> accessPoints.refusalOr(request, () -> abortMultipartUpload(request, body)))));
    }

    private static MockResponder simplePutResponder(boolean versioned, AccessPointRegistry accessPoints) {
        return responder(RequestMatchers.method("PUT").and(PutMpuMockResponders::notACopy),
                (request, body) -> accessPoints.refusalOr(request, () -> putObject(request, body, versioned)));
    }

    public static void registerAll(S3Server server) {
        registerAll(server, false);
    }

    public static void registerAll(S3Server server, boolean versioned) {
        registerAll(server, versioned, AccessPointRegistry.EMPTY);
    }

    public static void registerAll(S3Server server, boolean versioned, AccessPointRegistry accessPoints) {
        registerMultipartUpload(server, versioned, accessPoints);
        server.enqueueResponder(simplePutResponder(versioned, accessPoints));

        server.enqueueResponder(responder(
                RequestMatchers.method("GET"),
                (request, body) -> accessPoints.refusalOr(request, () -> S3ServiceHeader.apply(Response.builder())
                        .header("ETag", syntheticETag(request, "get", 0))
                        .body("mock-object-body")
                        .build())));
    }

    public static void registerDeleteObject(S3Server server, AccessPointRegistry accessPoints) {
        server.enqueueResponder(responder(RequestMatchers.method("DELETE").and(PutMpuMockResponders::isDeleteObject),
                (request, body) -> accessPoints.refusalOr(request, () -> deleteObject(request, body))));
    }

    static boolean isDeleteObject(Request request) {
        String path = request.path();
        int q = path.indexOf('?');
        if (q >= 0) {
            for (String parameter : path.substring(q + 1).split("&")) {
                String name = parameter.indexOf('=') < 0 ? parameter : parameter.substring(0, parameter.indexOf('='));
                if (!name.isEmpty() && !"x-id".equals(name)) {
                    return false;
                }
            }
            path = path.substring(0, q);
        }
        S3Host host = S3Host.of(request);
        if (host != null && host.pathIsKey()) {
            return path.length() > 1;
        }
        int slash = path.indexOf('/', 1);
        return slash > 0 && slash < path.length() - 1;
    }

    public static Response deleteObject(Request request, CapturedBody body) {
        return S3ServiceHeader.apply(Response.builder()).status(204).build();
    }

    public static void registerBadDigestOn(S3Server server, Predicate<Request> where) {
        server.enqueueResponder(responder(where, (request, body) -> badDigest(request)));
    }

    public static void registerBadDigestIn200On(S3Server server, Predicate<Request> where) {
        server.enqueueResponder(responder(where, (request, body) -> badDigestIn200(request)));
    }

    public static Response badDigestIn200(Request request) {
        return S3ServiceHeader.apply(Response.builder())
                .status(200)
                .header("Content-Type", "application/xml")
                .body("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" + BAD_DIGEST_ERROR)
                .build();
    }

    public static Response badDigest(Request request) {
        return S3ServiceHeader.apply(Response.builder())
                .status(400)
                .header("Content-Type", "application/xml")
                .body(BAD_DIGEST_ERROR)
                .build();
    }

    public static void registerRetryableErrorOnce(S3Server server, Predicate<Request> where) {
        server.enqueueResponder(new MockResponder() {
            private final AtomicBoolean fired = new AtomicBoolean();

            @Override
            public boolean matches(Request request) {
                return where.test(request) && fired.compareAndSet(false, true);
            }

            @Override
            public Response respond(Request request, byte[] body) {
                return internalError();
            }
        });
    }

    public static Response internalError() {
        return S3ServiceHeader.apply(Response.builder())
                .status(500)
                .header("Content-Type", "application/xml")
                .body("<Error><Code>InternalError</Code>"
                        + "<Message>We encountered an internal error. Please try again.</Message>"
                        + "<RequestId>MOCKSERVERMOCKREQID0</RequestId>"
                        + "<HostId>aGVpbWRhbGwtbW9jay1pZC0yLXBsYWNlaG9sZGVy</HostId></Error>")
                .build();
    }

    public static void registerListParts(S3Server server, UploadedParts uploaded) {
        registerListParts(server, uploaded, AccessPointRegistry.EMPTY);
    }

    public static void registerListParts(S3Server server, UploadedParts uploaded, AccessPointRegistry accessPoints) {
        server.enqueueResponder(responder(
                RequestMatchers.method("GET").and(query("uploadId")),
                (request, body) -> accessPoints.refusalOr(request, () -> listParts(request, uploaded, accessPoints))));
    }

    public static Response listParts(Request request, UploadedParts uploaded) {
        return listParts(request, uploaded, AccessPointRegistry.EMPTY);
    }

    public static Response listParts(Request request, UploadedParts uploaded, AccessPointRegistry accessPoints) {
        String key = key(request);
        int marker = intQueryParam(request, "part-number-marker", 0, 0);
        int maxParts = intQueryParam(request, "max-parts", 1000, 1);

        List<UploadedParts.Part> remaining = uploaded.parts().stream()
                .filter(part -> part.partNumber() > marker)
                .collect(Collectors.toList());
        int limit = Math.min(maxParts, uploaded.pageSize());
        boolean truncated = remaining.size() > limit;
        List<UploadedParts.Part> page = truncated ? remaining.subList(0, limit) : remaining;

        int nextMarker = page.isEmpty() ? 0 : page.get(page.size() - 1).partNumber();

        StringBuilder xml = new StringBuilder()
                .append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<ListPartsResult xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\">")
                .append("<Bucket>").append(bucket(request, accessPoints)).append("</Bucket>")
                .append("<Key>").append(listingKeyText(key, "ListParts")).append("</Key>")
                .append("<UploadId>").append(uploadIdOf(request)).append("</UploadId>")
                .append("<Initiator><ID>").append(MOCK_INITIATOR_ARN).append("</ID>")
                .append("<DisplayName>").append(MOCK_INITIATOR_NAME).append("</DisplayName>")
                .append("</Initiator>")
                .append("<Owner><ID>").append(hex32(key) + hex32(key + "|owner"))
                .append("</ID></Owner>")
                .append("<StorageClass>STANDARD</StorageClass>")
                .append("<ChecksumAlgorithm>CRC32</ChecksumAlgorithm>")
                .append("<ChecksumType>COMPOSITE</ChecksumType>")
                .append("<PartNumberMarker>").append(marker).append("</PartNumberMarker>")
                .append("<NextPartNumberMarker>").append(nextMarker)
                .append("</NextPartNumberMarker>")
                .append("<MaxParts>").append(maxParts).append("</MaxParts>")
                .append("<IsTruncated>").append(truncated).append("</IsTruncated>");
        for (UploadedParts.Part part : page) {
            xml.append("<Part>")
                    .append("<PartNumber>").append(part.partNumber()).append("</PartNumber>")
                    .append("<LastModified>").append(XML_DATE.format(S3ServiceHeader.LAST_MODIFIED))
                    .append("</LastModified>")
                    .append("<ETag>&quot;")
                    .append(eTagBody(key, "part-" + part.partNumber(), part.size()))
                    .append("&quot;</ETag>")
                    .append("<Size>").append(part.size()).append("</Size>")
                    .append("<ChecksumCRC32>").append(part.crc32Base64()).append("</ChecksumCRC32>")
                    .append("</Part>");
        }
        xml.append("</ListPartsResult>");

        return S3ServiceHeader.apply(Response.builder())
                .header("Content-Type", "application/xml")
                .body(xml.toString())
                .build();
    }

    public static Response putObject(Request request, CapturedBody body) {
        return putObject(request, body, false);
    }

    public static Response putObject(Request request, CapturedBody body, boolean versioned) {
        Response.ResponseBuilder builder = S3ServiceHeader.apply(Response.builder())
                .header("ETag", syntheticETag(request, "put", body.fullLength()));
        if (versioned) {
            builder.header("x-amz-version-id",
                    syntheticVersionId(request, "put", body.fullLength()));
        }
        Checksum checksum = clientChecksum(request, body);
        if (checksum == null) {
            checksum = serviceComputedChecksum(request, body);
        }
        if (checksum != null) {
            builder.header(checksum.header(), checksum.value());
            builder.header("x-amz-checksum-type", "FULL_OBJECT");
        }
        return builder.build();
    }

    public static Response createMultipartUpload(Request request, CapturedBody body) {
        return createMultipartUpload(request, body, false);
    }

    public static Response createMultipartUpload(Request request, CapturedBody body,
                                                 boolean versioned) {
        return createMultipartUpload(request, body, versioned, AccessPointRegistry.EMPTY);
    }

    public static Response createMultipartUpload(Request request, CapturedBody body, boolean versioned,
                                                 AccessPointRegistry accessPoints) {
        String key = key(request);
        Response.ResponseBuilder builder = S3ServiceHeader.apply(Response.builder()).body(
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<InitiateMultipartUploadResult xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\">"
                        + "<Bucket>" + bucket(request, accessPoints) + "</Bucket>"
                        + "<Key>" + listingKeyText(key, "CreateMultipartUpload") + "</Key>"
                        + "<UploadId>" + uploadIdFor(request) + "</UploadId>"
                        + "</InitiateMultipartUploadResult>");
        String algorithm = header(request, "x-amz-checksum-algorithm");
        if (algorithm != null) {
            builder.header("x-amz-checksum-algorithm", algorithm);
            String type = header(request, "x-amz-checksum-type");
            builder.header("x-amz-checksum-type", type != null ? type.toUpperCase(Locale.ROOT) : "COMPOSITE");
        }
        if (versioned) {
            builder.header("x-amz-version-id",
                    syntheticVersionId(request, "create", body.fullLength()));
        }
        return builder.build();
    }

    public static Response uploadPart(Request request, CapturedBody body) {
        return uploadPart(request, body, false);
    }

    public static Response uploadPart(Request request, CapturedBody body, boolean versioned) {
        String role = "part-" + queryParam(request, "partNumber");
        Response.ResponseBuilder builder = S3ServiceHeader.apply(Response.builder())
                .header("ETag", syntheticETag(request, role, body.fullLength()));
        Checksum checksum = clientChecksum(request, body);
        if (checksum != null) {
            builder.header(checksum.header(), checksum.value());
        }
        if (versioned) {
            builder.header("x-amz-version-id", syntheticVersionId(request, role, body.fullLength()));
        }
        return builder.build();
    }

    public static Response completeMultipartUpload(Request request, CapturedBody body) {
        return completeMultipartUpload(request, body, false);
    }

    public static Response completeMultipartUpload(Request request, CapturedBody body,
                                                   boolean versioned) {
        return completeMultipartUpload(request, body, versioned, AccessPointRegistry.EMPTY);
    }

    public static Response completeMultipartUpload(Request request, CapturedBody body, boolean versioned,
                                                   AccessPointRegistry accessPoints) {
        String key = key(request);
        String requestXml = new String(body.captured(), StandardCharsets.UTF_8);
        int parts = Math.max(countParts(requestXml), 1);

        StringBuilder xml = new StringBuilder()
                .append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<CompleteMultipartUploadResult xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\">")
                .append("<Location>https://").append(endpoint(request)).append('/')
                .append(locationPath(request))
                .append("</Location>")
                .append("<Bucket>").append(bucket(request, accessPoints)).append("</Bucket>")
                .append("<Key>").append(resultKeyText(key, "CompleteMultipartUpload")).append("</Key>")
                .append("<ETag>\"").append(hex32(key + "|complete|" + parts))
                .append('-').append(parts).append("\"</ETag>");

        ObjectChecksum checksum = completedObjectChecksum(request, requestXml, parts);
        if (checksum != null) {
            xml.append('<').append(checksum.element()).append('>').append(checksum.value())
                    .append("</").append(checksum.element()).append('>')
                    .append("<ChecksumType>").append(checksum.type()).append("</ChecksumType>");
        }
        xml.append("</CompleteMultipartUploadResult>");

        Response.ResponseBuilder builder = S3ServiceHeader.apply(Response.builder())
                .header("Content-Type", "application/xml")
                .body(xml.toString());
        if (versioned) {
            builder.header("x-amz-version-id",
                    syntheticVersionId(request, "complete-" + parts, body.fullLength()));
        }
        return builder.build();
    }

    public static Response noSuchUpload(Request request) {
        String uploadId = uploadIdOf(request);
        return S3ServiceHeader.apply(Response.builder()).status(404)
                .header("Content-Type", "application/xml")
                .body("<Error><Code>NoSuchUpload</Code><Message>The specified upload does not exist. The upload ID may"
                        + " be invalid, or the upload may have been aborted or completed.</Message>"
                        + "<UploadId>" + uploadId + "</UploadId>"
                        + "<RequestId>MOCKSERVERMOCKREQID0</RequestId>"
                        + "<HostId>aGVpbWRhbGwtbW9jay1pZC0yLXBsYWNlaG9sZGVy</HostId></Error>")
                .build();
    }

    public static Response abortMultipartUpload(Request request, CapturedBody body) {
        return S3ServiceHeader.apply(Response.builder()).status(204).build();
    }

    private static final class Checksum {
        private final String header;
        private final String value;

        private Checksum(String header, String value) {
            this.header = header;
            this.value = value;
        }

        public String header() {
            return header;
        }

        public String value() {
            return value;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            Checksum that = (Checksum) o;
            return Objects.equals(header, that.header)
                   && Objects.equals(value, that.value);
        }

        @Override
        public int hashCode() {
            int result = 0;
            result = 31 * result + Objects.hashCode(header);
            result = 31 * result + Objects.hashCode(value);
            return result;
        }

        @Override
        public String toString() {
            return "Checksum[header=" + header + ", value=" + value + "]";
        }
    }

    private static final class ObjectChecksum {
        private final String element;
        private final String value;
        private final String type;

        private ObjectChecksum(String element, String value, String type) {
            this.element = element;
            this.value = value;
            this.type = type;
        }

        public String element() {
            return element;
        }

        public String value() {
            return value;
        }

        public String type() {
            return type;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            ObjectChecksum that = (ObjectChecksum) o;
            return Objects.equals(element, that.element)
                   && Objects.equals(value, that.value)
                   && Objects.equals(type, that.type);
        }

        @Override
        public int hashCode() {
            int result = 0;
            result = 31 * result + Objects.hashCode(element);
            result = 31 * result + Objects.hashCode(value);
            result = 31 * result + Objects.hashCode(type);
            return result;
        }

        @Override
        public String toString() {
            return "ObjectChecksum[element=" + element + ", value=" + value + ", type=" + type + "]";
        }
    }

    private static Checksum clientChecksum(Request request, CapturedBody body) {
        for (String algorithm : CHECKSUM_ALGORITHMS) {
            String name = "x-amz-checksum-" + algorithm;
            String trailer = body.trailer(name);
            if (trailer != null) {
                return new Checksum(name, trailer);
            }
            String precomputed = header(request, name);
            if (precomputed != null) {
                return new Checksum(name, precomputed);
            }
        }
        return null;
    }

    private static Checksum serviceComputedChecksum(Request request, CapturedBody body) {
        String sha256 = header(request, "x-amz-content-sha256");
        boolean chunked = sha256 != null && sha256.startsWith("STREAMING")
                || header(request, "x-amz-trailer") != null;
        if (chunked || !body.complete()) {
            return null;
        }
        SdkChecksum checksum = SdkChecksum.forAlgorithm(DefaultChecksumAlgorithm.CRC64NVME);
        checksum.update(body.captured(), 0, body.captured().length);
        return new Checksum("x-amz-checksum-crc64nvme",
                Base64.getEncoder().encodeToString(checksum.getChecksumBytes()));
    }

    private static ObjectChecksum completedObjectChecksum(Request request, String requestXml,
                                                          int parts) {
        String declaredType = header(request, "x-amz-checksum-type");
        for (String algorithm : CHECKSUM_ALGORITHMS) {
            String declared = header(request, "x-amz-checksum-" + algorithm);
            if (declared != null) {
                return new ObjectChecksum(element(algorithm), declared,
                        declaredType != null ? declaredType.toUpperCase(Locale.ROOT) : "FULL_OBJECT");
            }
        }

        Matcher matcher = PART_CHECKSUM.matcher(requestXml);
        List<String> values = new ArrayList<>();
        String algorithmName = null;
        while (matcher.find()) {
            algorithmName = matcher.group(1);
            values.add(matcher.group(2));
        }
        if (algorithmName == null) {
            return null;
        }
        return new ObjectChecksum("Checksum" + algorithmName,
                composite(algorithmName, values) + "-" + parts,
                declaredType != null ? declaredType : "COMPOSITE");
    }

    private static String composite(String algorithmName, List<String> base64PartChecksums) {
        ByteArrayOutputStream concatenated = new ByteArrayOutputStream();
        for (String value : base64PartChecksums) {
            byte[] raw = Base64.getDecoder().decode(value);
            concatenated.write(raw, 0, raw.length);
        }
        SdkChecksum checksum = sdkChecksum(algorithmName);
        byte[] bytes = concatenated.toByteArray();
        checksum.update(bytes, 0, bytes.length);
        return Base64.getEncoder().encodeToString(checksum.getChecksumBytes());
    }

    private static SdkChecksum sdkChecksum(String algorithmName) {
        switch (algorithmName) {
            case "CRC32":
                return SdkChecksum.forAlgorithm(DefaultChecksumAlgorithm.CRC32);
            case "CRC32C":
                return SdkChecksum.forAlgorithm(DefaultChecksumAlgorithm.CRC32C);
            case "CRC64NVME":
                return SdkChecksum.forAlgorithm(DefaultChecksumAlgorithm.CRC64NVME);
            case "SHA1":
                return SdkChecksum.forAlgorithm(DefaultChecksumAlgorithm.SHA1);
            case "SHA256":
                return SdkChecksum.forAlgorithm(DefaultChecksumAlgorithm.SHA256);
            default:
                throw new IllegalArgumentException("unknown checksum algorithm " + algorithmName);
        }
    }

    private static String element(String algorithm) {
        return "Checksum" + algorithm.toUpperCase(Locale.ROOT);
    }

    private static int countParts(String requestXml) {
        Matcher matcher = PART_ELEMENT.matcher(requestXml);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    private static boolean notACopy(Request request) {
        return header(request, "x-amz-copy-source") == null;
    }

    private static MockResponder responder(Predicate<Request> filter,
                                           BiFunction<Request, CapturedBody, Response> producer) {
        return new MockResponder() {
            @Override
            public boolean matches(Request request) {
                return filter.test(request);
            }

            @Override
            public Response respond(Request request, byte[] body) {
                return respond(request, CapturedBody.of(body));
            }

            @Override
            public Response respond(Request request, CapturedBody body) {
                return notModelledOr(request, () -> producer.apply(request, body));
            }
        };
    }

    public static Response notModelledOr(Request request, Supplier<Response> answer) {
        try {
            return answer.get();
        } catch (KeyNotModelledException notModelled) {
            return AccessPointRegistry.notModelled(request, notModelled.getMessage());
        }
    }

    static final class KeyNotModelledException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        KeyNotModelledException(String message) {
            super(message);
        }
    }

    private static String syntheticETag(Request request, String role, long length) {
        return '"' + eTagBody(key(request), role, length) + '"';
    }

    private static String eTagBody(String key, String role, long length) {
        return hex32(key + "|" + role + "|" + length);
    }

    private static String syntheticVersionId(Request request, String role, long length) {
        String hex = hex32(key(request) + "|version|" + role + "|" + length);
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(hex.substring(0, 16).getBytes(StandardCharsets.UTF_8));
    }

    private static String hex32(String seed) {
        long a = 0xcbf29ce484222325L;
        for (byte b : seed.getBytes(StandardCharsets.UTF_8)) {
            a = (a ^ (b & 0xFF)) * 0x100000001b3L;
        }
        long c = Long.rotateLeft(a, 27) * 0x9E3779B97F4A7C15L;
        return String.format("%016x%016x", a, c);
    }

    static String key(Request request) {
        String decoded = decodedPath(request);
        String noSlash = decoded.startsWith("/") ? decoded.substring(1) : decoded;
        S3Host host = S3Host.of(request);
        if (host == null || host.style() != S3Host.Style.PATH_STYLE) {
            return noSlash;
        }
        int slash = noSlash.indexOf('/');
        String key = slash < 0 ? "" : noSlash.substring(slash + 1);
        if (climbsAboveRoot(key)) {
            throw new KeyNotModelledException("S3's answer to the path-style key \"" + escapedKey(key) + "\""
                    + ", whose dot segments climb out of the bucket, is not captured; this mock does not model it");
        }
        return key;
    }

    private static String decodedPath(Request request) {
        String path = request.path();
        int q = path.indexOf('?');
        String noQuery = q < 0 ? path : path.substring(0, q);
        try {
            return SdkHttpUtils.urlDecode(noQuery.replace("+", "%2B"));
        } catch (IllegalArgumentException malformed) {
            return noQuery;
        }
    }

    private static boolean climbsAboveRoot(String key) {
        int depth = 0;
        for (String segment : key.split("/", -1)) {
            if ("..".equals(segment)) {
                depth--;
                if (depth < 0) {
                    return true;
                }
            } else if (!".".equals(segment)) {
                depth++;
            }
        }
        return false;
    }

    private static String uploadIdFor(Request request) {
        String key = key(request);
        return UPLOAD_ID_ALPHABET.matcher(key).matches() ? "mock-upload-" + key : "mock-upload-" + hex32(key);
    }

    private static String uploadIdOf(Request request) {
        String raw = queryParam(request, "uploadId");
        try {
            String decoded = SdkHttpUtils.urlDecode(raw.replace("+", "%2B"));
            return UPLOAD_ID_ALPHABET.matcher(decoded).matches() ? decoded : raw;
        } catch (IllegalArgumentException malformed) {
            return raw;
        }
    }

    static String listingKeyText(String key, String operation) {
        requireEchoed(key, operation);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            switch (c) {
                case '&':
                    out.append("&amp;");
                    break;
                case '<':
                    out.append("&lt;");
                    break;
                case '>':
                    out.append("&gt;");
                    break;
                case '\'':
                    out.append("&apos;");
                    break;
                case '"':
                    out.append("&quot;");
                    break;
                default:
                    out.append(c);
            }
        }
        return out.toString();
    }

    static String resultKeyText(String key, String operation) {
        requireEchoed(key, operation);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < key.length(); ) {
            int cp = key.codePointAt(i);
            if (cp == '&') {
                out.append("&amp;");
            } else if (cp == '<') {
                out.append("&lt;");
            } else if (cp == '>') {
                out.append("&gt;");
            } else if (Character.isSupplementaryCodePoint(cp)) {
                out.append("&#x").append(Integer.toHexString(cp)).append(';');
            } else {
                out.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
        }
        return out.toString();
    }

    private static String escapedKey(String key) {
        StringBuilder escaped = new StringBuilder();
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            escaped.append(c < 0x20 || c > 0x7E ? String.format("\\u%04X", (int) c) : String.valueOf(c));
        }
        return escaped.toString();
    }

    private static void requireEchoed(String key, String operation) {
        if (!echoesKey(key)) {
            throw new KeyNotModelledException("S3's rendering of the key \"" + escapedKey(key) + "\" in a " + operation
                    + " result is not captured; this mock does not model it");
        }
    }

    private static String locationPath(Request request) {
        String decoded = decodedPath(request);
        String noSlash = decoded.startsWith("/") ? decoded.substring(1) : decoded;
        try {
            return URLEncoder.encode(noSlash, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String bucket(Request request, AccessPointRegistry accessPoints) {
        S3Host host = S3Host.of(request);
        if (host == null || host.style() == S3Host.Style.UNRECOGNIZED) {
            return DEFAULT_BUCKET;
        }
        if (host.style() == S3Host.Style.PATH_STYLE) {
            String path = request.path();
            int q = path.indexOf('?');
            String noQuery = q < 0 ? path : path.substring(0, q);
            String segment = noQuery.startsWith("/") ? noQuery.substring(1) : noQuery;
            int slash = segment.indexOf('/');
            segment = slash < 0 ? segment : segment.substring(0, slash);
            return segment.isEmpty() ? DEFAULT_BUCKET : accessPoints.bucket(host, segment);
        }
        return accessPoints.bucket(host, host.bucket());
    }

    private static String endpoint(Request request) {
        String host = header(request, "Host");
        if (host == null) {
            return DEFAULT_BUCKET + ".s3." + DEFAULT_REGION + ".amazonaws.com";
        }
        int colon = host.indexOf(':');
        return colon < 0 ? host : host.substring(0, colon);
    }

    private static String header(Request request, String name) {
        List<String> values = request.headers().get(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    private static String queryParam(Request request, String name) {
        String path = request.path();
        int q = path.indexOf('?');
        if (q < 0) {
            return "";
        }
        for (String pair : path.substring(q + 1).split("&")) {
            int eq = pair.indexOf('=');
            String k = eq < 0 ? pair : pair.substring(0, eq);
            if (k.equals(name)) {
                return eq < 0 ? "" : pair.substring(eq + 1);
            }
        }
        return "";
    }

    private static Predicate<Request> query(String name) {
        return request -> {
            String path = request.path();
            int q = path.indexOf('?');
            if (q < 0) {
                return false;
            }
            for (String pair : path.substring(q + 1).split("&")) {
                int eq = pair.indexOf('=');
                if ((eq < 0 ? pair : pair.substring(0, eq)).equals(name)) {
                    return true;
                }
            }
            return false;
        };
    }

    private static int intQueryParam(Request request, String name, int fallback, int minimum) {
        String value = queryParam(request, name);
        if (value.isEmpty()) {
            return fallback;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be an integer, was '" + value
                    + "' — real S3 answers InvalidArgument here, which this mock does not model", e);
        }
        if (parsed < minimum) {
            throw new IllegalArgumentException(name + " must be at least " + minimum + ", was "
                    + parsed + " — real S3 answers InvalidArgument here, which this mock does not"
                    + " model");
        }
        return parsed;
    }
}
