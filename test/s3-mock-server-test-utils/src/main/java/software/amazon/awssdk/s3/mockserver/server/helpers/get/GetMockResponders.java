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

package software.amazon.awssdk.s3.mockserver.server.helpers.get;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import software.amazon.awssdk.s3.mockserver.server.HeaderOctets;
import software.amazon.awssdk.s3.mockserver.server.MockResponder;
import software.amazon.awssdk.s3.mockserver.server.Request;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.server.ServedVersion;
import software.amazon.awssdk.s3.mockserver.server.helpers.S3Host;
import software.amazon.awssdk.s3.mockserver.server.helpers.S3ServiceHeader;
import software.amazon.awssdk.utils.ImmutableMap;

public final class GetMockResponders {

    private static final int MAX_PART_NUMBER = 10000;
    private static final Pattern FIRST_BYTE = Pattern.compile("^bytes=(\\d*)-(\\d*)$");
    private static final Pattern CONTENT_RANGE_START = Pattern.compile("bytes\\s+(\\d+)-");

    private static final int MD5_LENGTH = 16;

    private static final Map<String, String> RESPONSE_OVERRIDES = ImmutableMap.of(
            "response-content-type", "Content-Type",
            "response-content-language", "Content-Language",
            "response-content-disposition", "Content-Disposition",
            "response-content-encoding", "Content-Encoding",
            "response-cache-control", "Cache-Control");

    private static final Pattern ENCODED_WORD = Pattern.compile("=\\?[^?\\s]+\\?[BbQq]\\?[^?\\s]*\\?=");

    private static final String RESPONSE_EXPIRES = "response-expires";

    private GetMockResponders() {
    }

    public static Map<String, String> responseOverrides() {
        return Collections.unmodifiableMap(RESPONSE_OVERRIDES);
    }

    public static void register(S3Server server, String key, StoredObject object) {
        server.enqueueResponder(responderFor(key, object));
    }

    public static MockResponder responderFor(String key, StoredObject object) {
        return serving(Collections.singletonList(new ServedVersion(key, object.payload(), false)),
                request -> ("GET".equalsIgnoreCase(request.method())
                        || "HEAD".equalsIgnoreCase(request.method()))
                        && matchesKey(request, key),
                (request, body) -> respond(request, object));
    }

    public static void register(S3Server server, String key, VersionedObject stack) {
        server.enqueueResponder(responderFor(key, stack));
    }

    public static MockResponder responderFor(String key, VersionedObject stack) {
        return serving(versionsOf(key, stack.versions(), false),
                request -> ("GET".equalsIgnoreCase(request.method())
                        || "HEAD".equalsIgnoreCase(request.method()))
                        && matchesKey(request, key),
                (request, body) -> respond(request, stack));
    }

    public static void registerCorrupting(S3Server server, String key, StoredObject object) {
        server.enqueueResponder(corruptingResponderFor(key, object));
    }

    public static void registerCorruptingChunkAt(S3Server server, String key, StoredObject object, int chunkStart) {
        server.enqueueResponder(serving(Collections.singletonList(new ServedVersion(key, object.payload(), true)),
                request -> ("GET".equalsIgnoreCase(request.method())
                        || "HEAD".equalsIgnoreCase(request.method()))
                        && matchesKey(request, key),
                (request, body) -> {
                    Response response = respond(request, object);
                    return bodyStart(response) == chunkStart ? corrupt(response) : response;
                }));
    }

    private static long bodyStart(Response response) {
        if (response.body() == null || response.body().length == 0) {
            return -1;
        }
        List<String> range = response.headers().get("Content-Range");
        if (range == null || range.isEmpty()) {
            range = response.headers().get("x-amz-content-range");
        }
        if (range == null || range.isEmpty()) {
            return response.statusCode() == 200 ? 0 : -1;
        }
        Matcher m = CONTENT_RANGE_START.matcher(range.get(0));
        return m.find() ? Long.parseLong(m.group(1)) : -1;
    }

    public static void registerSwitchingAfterFirstRequest(S3Server server, String key,
                                                          StoredObject before, StoredObject after) {
        AtomicBoolean served = new AtomicBoolean();
        server.enqueueResponder(serving(versionsOf(key, Collections.unmodifiableList(Arrays.asList(before, after)), false),
                request -> ("GET".equalsIgnoreCase(request.method())
                        || "HEAD".equalsIgnoreCase(request.method()))
                        && matchesKey(request, key),
                (request, body) -> respond(request, served.getAndSet(true) ? after : before)));
    }

    public static void registerSwitchingAfterFirstRequest(S3Server server, String key,
                                                          VersionedObject before,
                                                          VersionedObject after) {
        AtomicBoolean served = new AtomicBoolean();
        List<StoredObject> versions = new java.util.ArrayList<>(before.versions());
        versions.addAll(after.versions());
        server.enqueueResponder(serving(versionsOf(key, versions, false),
                request -> ("GET".equalsIgnoreCase(request.method())
                        || "HEAD".equalsIgnoreCase(request.method()))
                        && matchesKey(request, key),
                (request, body) -> respond(request, served.getAndSet(true) ? after : before)));
    }

    public static void registerMissing(S3Server server, String key) {
        server.enqueueResponder(missingResponderFor(key));
    }

    public static MockResponder missingResponderFor(String key) {
        return MockResponder.of(
                request -> ("GET".equalsIgnoreCase(request.method())
                        || "HEAD".equalsIgnoreCase(request.method()))
                        && matchesKey(request, key),
                (request, body) -> withoutOverride(noSuchKey(request, key), overridesAskedFor(request), request));
    }

    public static boolean eTagMatches(String ifMatch, String eTag) {
        String value = ifMatch.trim();
        if ("*".equals(value)) {
            return true;
        }
        for (String candidate : value.split(",")) {
            if (candidate.trim().equals(eTag)) {
                return true;
            }
        }
        return false;
    }

    private static Response evaluateConditionals(Request request, StoredObject object, boolean head,
                                                 String versionId) {
        String ifMatch = headerOrNull(request, "If-Match");
        if (ifMatch != null && !eTagMatches(ifMatch, object.eTag())) {
            return preconditionFailed(head);
        }
        String ifNoneMatch = headerOrNull(request, "If-None-Match");
        if (ifNoneMatch != null && eTagMatches(ifNoneMatch, object.eTag())) {
            return notModified(object, versionId);
        }
        return null;
    }

    private static Response notModified(StoredObject object, String versionId) {
        if (!object.objectHeaders().isEmpty()) {
            throw new IllegalArgumentException("S3's 304 for an object stored with " + object.objectHeaders().keySet()
                    + " is not captured; only the validators of an object without stored headers are modelled");
        }
        Response.ResponseBuilder builder =
                S3ServiceHeader.applyWithLastModified(Response.builder())
                        .status(304)
                        .header("ETag", object.eTag());
        return withVersionId(builder, versionId).build();
    }

    private static void withTagsAndMetadata(Response.ResponseBuilder builder, StoredObject object) {
        if (!object.tags().isEmpty()) {
            builder.header("x-amz-tagging-count", String.valueOf(object.tags().size()));
        }
        object.userMetadata().forEach((key, value) -> {
            String name = "x-amz-meta-" + key.toLowerCase(java.util.Locale.ROOT);
            builder.header(name, value.isEmpty() ? value : storedValue(name, value));
        });
        object.objectHeaders().forEach((name, value) -> builder.header(name, storedValue(name, value)));
    }

    private static String storedValue(String name, String value) {
        if (!isModelledStoredValue(value)) {
            throw new IllegalArgumentException("S3's rendering of a stored " + name + "=" + describe(value)
                    + " on a read is not captured; only printable ASCII without edge spaces, and not an RFC 2047"
                    + " encoded word (or empty user metadata), is modelled");
        }
        return value;
    }

    public static boolean isModelledStoredValue(String value) {
        return isModelledOverrideValue(value) && !ENCODED_WORD.matcher(value).find();
    }

    private static Map<String, String> overridesAskedFor(Request request) {
        Map<String, String> headers = new LinkedHashMap<>();
        String path = request.path();
        int q = path.indexOf('?');
        if (q < 0) {
            return headers;
        }
        for (String pair : path.substring(q + 1).split("&")) {
            int eq = pair.indexOf('=');
            String name = eq < 0 ? pair : pair.substring(0, eq);
            if (name.equals(RESPONSE_EXPIRES)) {
                throw new IllegalArgumentException("S3's answer to " + RESPONSE_EXPIRES + " is not modelled: " + path);
            }
            String header = RESPONSE_OVERRIDES.get(name);
            if (header == null) {
                continue;
            }
            if (eq < 0 || headers.containsKey(header)) {
                throw new IllegalArgumentException("S3's answer to " + name + " with no value or given twice is not captured: "
                        + path);
            }
            String raw = pair.substring(eq + 1);
            if (raw.indexOf('+') >= 0) {
                throw new IllegalArgumentException("S3's reading of a raw '+' in " + name + " is not captured: " + path);
            }
            String value = urlDecodeUtf8(raw);
            if (!isModelledOverrideValue(value)) {
                throw new IllegalArgumentException("S3's rendering of " + name + "=" + describe(value)
                        + " as a header is not captured; only printable ASCII without edge spaces is modelled");
            }
            headers.put(header, value);
        }
        return headers;
    }

    private static Response withoutOverride(Response response, Map<String, String> overrides, Request request) {
        if (!overrides.isEmpty()) {
            throw new IllegalArgumentException("S3's answer to a response-* override on a " + response.statusCode()
                    + " is not captured: " + request.path());
        }
        return response;
    }

    public static boolean isModelledOverrideValue(String value) {
        if (value.isEmpty() || value.charAt(0) == ' ' || value.charAt(value.length() - 1) == ' ') {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                return false;
            }
        }
        return true;
    }

    private static String describe(String value) {
        return HeaderOctets.escaped(value);
    }

    private static Response.ResponseBuilder withVersionId(Response.ResponseBuilder builder,
                                                          String versionId) {
        return versionId == null ? builder : builder.header("x-amz-version-id", versionId);
    }

    private static Response preconditionFailed(boolean head) {
        Response.ResponseBuilder builder = S3ServiceHeader.apply(Response.builder()).status(412);
        if (head) {
            return builder.build();
        }
        return builder
                .header("Content-Type", "application/xml")
                .body("<Error><Code>PreconditionFailed</Code>"
                        + "<Message>At least one of the pre-conditions you specified did not hold"
                        + "</Message>"
                        + "<Condition>If-Match</Condition>"
                        + "<RequestId>MOCKSERVERMOCKREQID0</RequestId>"
                        + "<HostId>aGVpbWRhbGwtbW9jay1pZC0yLXBsYWNlaG9sZGVy</HostId></Error>")
                .build();
    }

    public static boolean unsatisfiable(String range, long size) {
        Matcher m = FIRST_BYTE.matcher(range.trim());
        if (!m.matches()) {
            return false;
        }
        if (m.group(1).isEmpty()) {
            return "0".equals(m.group(2));
        }
        return Long.parseLong(m.group(1)) >= size;
    }

    private static Response invalidRange(Request request, String range, long size) {
        Response.ResponseBuilder builder = S3ServiceHeader.apply(Response.builder()).status(416);
        if ("HEAD".equalsIgnoreCase(request.method())) {
            return builder.build();
        }
        return builder
                .header("Content-Type", "application/xml")
                .body("<Error><Code>InvalidRange</Code>"
                        + "<Message>The requested range is not satisfiable</Message>"
                        + "<RangeRequested>" + range + "</RangeRequested>"
                        + "<ActualObjectSize>" + size + "</ActualObjectSize>"
                        + "<RequestId>MOCKSERVERMOCKREQID0</RequestId>"
                        + "<HostId>aGVpbWRhbGwtbW9jay1pZC0yLXBsYWNlaG9sZGVy</HostId></Error>")
                .build();
    }

    private static Response invalidPartNumber(Request request, int partNumber, int partCount) {
        Response.ResponseBuilder builder = S3ServiceHeader.apply(Response.builder()).status(416);
        if ("HEAD".equalsIgnoreCase(request.method())) {
            return builder.build();
        }
        return builder
                .header("Content-Type", "application/xml")
                .body("<Error><Code>InvalidPartNumber</Code>"
                        + "<Message>The requested partnumber is not satisfiable</Message>"
                        + "<PartNumberRequested>" + partNumber + "</PartNumberRequested>"
                        + "<ActualPartCount>" + partCount + "</ActualPartCount>"
                        + "<RequestId>MOCKSERVERMOCKREQID0</RequestId>"
                        + "<HostId>aGVpbWRhbGwtbW9jay1pZC0yLXBsYWNlaG9sZGVy</HostId></Error>")
                .build();
    }

    private static Response noSuchKey(Request request, String key) {
        Response.ResponseBuilder builder = S3ServiceHeader.apply(Response.builder()).status(404);
        if ("HEAD".equalsIgnoreCase(request.method())) {
            return builder.build();
        }
        return builder
                .header("Content-Type", "application/xml")
                .body("<Error><Code>NoSuchKey</Code>"
                        + "<Message>The specified key does not exist.</Message>"
                        + "<Key>" + key + "</Key>"
                        + "<RequestId>MOCKSERVERMOCKREQID0</RequestId>"
                        + "<HostId>aGVpbWRhbGwtbW9jay1pZC0yLXBsYWNlaG9sZGVy</HostId></Error>")
                .build();
    }

    private static Response noSuchVersion(Request request, String versionId) {
        Response.ResponseBuilder builder = S3ServiceHeader.apply(Response.builder()).status(404);
        if ("HEAD".equalsIgnoreCase(request.method())) {
            return builder.build();
        }
        return builder
                .header("Content-Type", "application/xml")
                .body("<Error><Code>NoSuchVersion</Code>"
                        + "<Message>The specified version does not exist.</Message>"
                        + "<VersionId>" + versionId + "</VersionId>"
                        + "<RequestId>MOCKSERVERMOCKREQID0</RequestId>"
                        + "<HostId>aGVpbWRhbGwtbW9jay1pZC0yLXBsYWNlaG9sZGVy</HostId></Error>")
                .build();
    }

    public static MockResponder corruptingResponderFor(String key, StoredObject object) {
        return serving(Collections.singletonList(new ServedVersion(key, object.payload(), true)),
                request -> ("GET".equalsIgnoreCase(request.method())
                        || "HEAD".equalsIgnoreCase(request.method()))
                        && matchesKey(request, key),
                (request, body) -> corrupt(respond(request, object)));
    }

    private static MockResponder serving(List<ServedVersion> served, Predicate<Request> filter,
                                         BiFunction<Request, byte[], Response> producer) {
        MockResponder plain = MockResponder.of(filter, producer);
        return new MockResponder() {
            @Override
            public boolean matches(Request request) {
                return plain.matches(request);
            }

            @Override
            public Response respond(Request request, byte[] body) {
                return plain.respond(request, body);
            }

            @Override
            public List<ServedVersion> servedVersions() {
                return served;
            }
        };
    }

    private static List<ServedVersion> versionsOf(String key, List<StoredObject> versions, boolean altered) {
        Map<String, ServedVersion> byContent = new LinkedHashMap<>();
        for (StoredObject version : versions) {
            byContent.putIfAbsent(version.payload().contentKey(),
                    new ServedVersion(key, version.payload(), altered));
        }
        return Collections.unmodifiableList(new ArrayList<>(byContent.values()));
    }

    private static Response corrupt(Response response) {
        byte[] body = response.body();
        if (body == null || body.length == 0) {
            return response;
        }
        byte[] flipped = body.clone();
        flipped[0]++;
        return response.toBuilder().body(flipped).build();
    }

    public static Response respond(Request request, VersionedObject stack) {
        String requested = queryParam(request, "versionId");
        StoredObject selected = requested == null ? stack.current() : stack.version(requested);
        if (selected == null) {
            return withoutOverride(noSuchVersion(request, requested), overridesAskedFor(request), request);
        }
        return respond(request, selected, true);
    }

    public static Response respond(Request request, StoredObject object) {
        return respond(request, object, false);
    }

    private static Response respond(Request request, StoredObject object, boolean versioned) {
        boolean head = "HEAD".equalsIgnoreCase(request.method());
        String versionId = versioned ? object.versionId() : null;

        Map<String, String> overrides = overridesAskedFor(request);
        Response conditional = evaluateConditionals(request, object, head, versionId);
        if (conditional != null) {
            return withoutOverride(conditional, overrides, request);
        }

        boolean checksumMode = "ENABLED".equalsIgnoreCase(headerOrNull(request, "x-amz-checksum-mode"));
        boolean appendMd5 = !head && !checksumMode
                && "append-md5".equalsIgnoreCase(headerOrNull(request, "x-amz-te"));

        Integer partNumber = intQueryParam(request, "partNumber");
        String rangeHeader = headerOrNull(request, "Range");

        int off;
        int len;
        if (partNumber != null && partNumber <= MAX_PART_NUMBER && partNumber > object.partCount()) {
            return withoutOverride(invalidPartNumber(request, partNumber, object.partCount()), overrides, request);
        }
        if (partNumber != null) {
            off = object.partOffset(partNumber);
            len = object.partLength(partNumber);
        } else if (rangeHeader != null && unsatisfiable(rangeHeader, object.size())) {
            return withoutOverride(invalidRange(request, rangeHeader, object.size()), overrides, request);
        } else if (rangeHeader != null) {
            long[] window = object.windowForRange(rangeHeader);
            off = (int) window[0];
            len = (int) window[1];
        } else {
            off = 0;
            len = object.size();
        }
        boolean scopedRead = partNumber != null || rangeHeader != null;

        Response.ResponseBuilder builder = withVersionId(
                S3ServiceHeader.applyWithLastModified(Response.builder()), versionId)
                .header("Accept-Ranges", "bytes")
                .header("Content-Type", object.contentType())
                .header("ETag", object.eTag());
        withTagsAndMetadata(builder, object);
        overrides.forEach(builder::header);

        if (appendMd5) {
            builder.status(200).header("x-amz-transfer-encoding", "append-md5");
            if (scopedRead) {
                builder.header("x-amz-content-range",
                        "bytes " + off + "-" + (off + len - 1) + "/" + object.size());
            }
            if (object.multipart() && partNumber != null) {
                builder.header("x-amz-mp-parts-count", String.valueOf(object.partCount()));
            }
            return builder.body(bodyWithAppendedMd5(object, off, len)).build();
        }

        boolean wholeObject = off == 0 && len == object.size();
        if (scopedRead) {
            builder.status(206)
                    .header("Content-Range", "bytes " + off + "-" + (off + len - 1) + "/" + object.size());
        } else {
            builder.status(200);
        }

        if (checksumMode) {
            String checksum;
            if (scopedRead) {
                Integer part = partNumber != null
                        ? partNumber
                        : object.partCoveringExactly(off, len);
                String partValue = part == null ? null : object.partChecksum(part);
                checksum = partValue != null
                        ? partValue
                        : (wholeObject ? object.storedChecksum() : null);
            } else {
                checksum = object.storedChecksum();
            }
            if (checksum != null) {
                builder.header(object.algorithm().headerName(), checksum);
                builder.header("x-amz-checksum-type", object.checksumType().name());
            }
        }

        if (object.multipart() && partNumber != null) {
            builder.header("x-amz-mp-parts-count", String.valueOf(object.partCount()));
        }

        if (head) {
            return builder.header("Content-Length", String.valueOf(len)).build();
        }
        return builder.body(rangeBytes(object, off, len)).build();
    }

    private static byte[] rangeBytes(StoredObject object, int off, int len) {
        return object.payload().toByteArray(off, len);
    }

    private static byte[] bodyWithAppendedMd5(StoredObject object, int off, int len) {
        byte[] out = new byte[len + MD5_LENGTH];
        byte[] body = object.payload().toByteArray(off, len);
        System.arraycopy(body, 0, out, 0, len);
        byte[] md5 = object.appendedMd5(off, len);
        System.arraycopy(md5, 0, out, len, md5.length);
        return out;
    }

    public static boolean matchesKey(Request request, String key) {
        String path = request.path();
        int q = path.indexOf('?');
        String raw = q < 0 ? path : path.substring(0, q);
        String noQuery;
        try {
            noQuery = urlDecodeUtf8(raw.replace("+", "%2B"));
        } catch (IllegalArgumentException malformed) {
            noQuery = raw;
        }
        boolean virtualHosted = noQuery.equals("/" + key);
        boolean pathStyle = noQuery.endsWith("/" + key)
                && noQuery.indexOf('/', 1) == noQuery.length() - key.length() - 1;
        String host = headerOrNull(request, "Host");
        if (host == null) {
            return virtualHosted;
        }
        S3Host parsed = S3Host.parse(host);
        if (parsed.style() == S3Host.Style.UNRECOGNIZED) {
            return host.contains(".s3.") || host.contains(".s3-") ? virtualHosted : pathStyle;
        }
        return parsed.pathIsKey() ? virtualHosted : pathStyle;
    }

    private static String headerOrNull(Request request, String name) {
        List<String> values = request.headers().get(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    private static Integer intQueryParam(Request request, String name) {
        String raw = queryParam(request, name);
        return raw == null ? null : Integer.valueOf(raw);
    }

    private static String queryParam(Request request, String name) {
        String path = request.path();
        int q = path.indexOf('?');
        if (q < 0) {
            return null;
        }
        for (String pair : path.substring(q + 1).split("&")) {
            int eq = pair.indexOf('=');
            String k = eq < 0 ? pair : pair.substring(0, eq);
            if (k.equals(name) && eq >= 0) {
                String raw = pair.substring(eq + 1).replace("+", "%2B");
                return urlDecodeUtf8(raw);
            }
        }
        return null;
    }

    private static String urlDecodeUtf8(String raw) {
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
