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

package software.amazon.awssdk.s3.mockserver.server.helpers.fsx;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import software.amazon.awssdk.s3.mockserver.helpers.CaseInsensitiveTreeMap;
import software.amazon.awssdk.s3.mockserver.server.CapturedBody;
import software.amazon.awssdk.s3.mockserver.server.MockResponder;
import software.amazon.awssdk.s3.mockserver.server.Request;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.ServedVersion;
import software.amazon.awssdk.s3.mockserver.server.helpers.AccessPoint;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.StoredObject;
import software.amazon.awssdk.s3.mockserver.server.helpers.list.ListingPosition;

public enum FsxProfile {
    ONTAP("FSX_ONTAP", false),
    OPENZFS("FSX_OPENZFS", true);

    public enum Deployment {
        US_EAST_1,
        US_WEST_2;

        public static Deployment of(String region) {
            return "us-west-2".equals(region) ? US_WEST_2 : US_EAST_1;
        }
    }

    public static final String SSE_FSX = "aws:fsx";

    private static final Pattern LISTING_TEXT =
            Pattern.compile("<(Key|Prefix|StartAfter|Delimiter)>([^<]*)</\\1>");
    private static final Pattern CHECKSUM_ELEMENT = Pattern.compile("<(Checksum[A-Za-z0-9]*)>[^<]*</\\1>");
    private static final Pattern CONDITION_ELEMENT = Pattern.compile("<Condition>[^<]*</Condition>");
    private static final Pattern MULTIPART_ETAG = Pattern.compile("(&quot;|\")([0-9a-f]{32})-\\d+(&quot;|\")");
    private static final Pattern PLAIN_ETAG = Pattern.compile("^\"[0-9a-f]{32}\"$");
    private static final Pattern KEY_COUNT = Pattern.compile("<KeyCount>[^<]*</KeyCount>");
    private static final Pattern MAX_KEYS = Pattern.compile("<MaxKeys>[^<]*</MaxKeys>");
    private static final Pattern NEXT_TOKEN = Pattern.compile("<NextContinuationToken>[^<]*</NextContinuationToken>");
    private static final Pattern CONTINUATION_TOKEN = Pattern.compile("<ContinuationToken>[^<]*</ContinuationToken>");
    private static final Pattern BUCKET = Pattern.compile("<Bucket>[^<]*</Bucket>");
    private static final Pattern NAME = Pattern.compile("<Name>[^<]*</Name>");
    private static final Pattern UPLOAD_ID_ELEMENT = Pattern.compile("<UploadId>[^<]*</UploadId>");
    private static final Pattern PLAIN_XML_ETAG = Pattern.compile("<ETag>(&quot;|\")([0-9a-f]{32})(&quot;|\")</ETag>");
    private static final Pattern INITIATOR = Pattern.compile("<Initiator>.*?</Initiator>");
    private static final Pattern OWNER = Pattern.compile("<Owner>.*?</Owner>");
    private static final Pattern STORAGE_CLASS = Pattern.compile("<StorageClass>[^<]*</StorageClass>");
    private static final Pattern KEY_ELEMENT = Pattern.compile("<Key>[^<]*</Key>");
    private static final Pattern LOCATION = Pattern.compile("<Location>[^<]*</Location>");
    private static final Pattern LOCATION_HOST = Pattern.compile("<Location>https?://[^/]*/");

    private final String storageClass;
    private final boolean keepsPartsAndChecksums;

    FsxProfile(String storageClass, boolean keepsPartsAndChecksums) {
        this.storageClass = storageClass;
        this.keepsPartsAndChecksums = keepsPartsAndChecksums;
    }

    public String storageClass() {
        return storageClass;
    }

    public boolean keepsPartsAndChecksums() {
        return keepsPartsAndChecksums;
    }

    public StoredObject stored(StoredObject uploaded) {
        return keepsPartsAndChecksums ? uploaded : uploaded.asOnePart();
    }

    public Response respond(Request request, AccessPoint accessPoint, Function<Request, Response> s3) {
        return respond(request, accessPoint, s3, Deployment.of(accessPoint.region()));
    }

    public Response respond(Request request, AccessPoint accessPoint, Function<Request, Response> s3,
                            Deployment deployment) {
        Operation op = Operation.of(request);
        Response refused = refusal(request, op, deployment);
        if (refused != null) {
            return refused;
        }
        Response answer = s3.apply(withoutAppendMd5(request));
        return reshape(request, op, accessPoint, answer);
    }

    public MockResponder responder(MockResponder s3, AccessPoint accessPoint) {
        return responder(s3, accessPoint, Deployment.of(accessPoint.region()));
    }

    public MockResponder responder(MockResponder s3, AccessPoint accessPoint, Deployment deployment) {
        FsxProfile profile = this;
        return new MockResponder() {
            @Override
            public boolean matches(Request request) {
                return s3.matches(request);
            }

            @Override
            public Response respond(Request request, byte[] body) {
                return profile.respond(request, accessPoint, r -> s3.respond(r, body), deployment);
            }

            @Override
            public Response respond(Request request, CapturedBody body) {
                return profile.respond(request, accessPoint, r -> s3.respond(r, body), deployment);
            }

            @Override
            public List<ServedVersion> servedVersions() {
                return s3.servedVersions();
            }
        };
    }

    private Response refusal(Request request, Operation op, Deployment deployment) {
        if (op == Operation.COMPLETE && this == OPENZFS && deployment == Deployment.US_WEST_2
                && header(request, "x-amz-mp-object-size") != null) {
            return notImplemented();
        }
        if (!op.writesAnObject()) {
            return null;
        }
        String acl = header(request, "x-amz-acl");
        if (acl != null && !"bucket-owner-full-control".equals(acl)) {
            return error(400, "InvalidArgument", "Value for x-amz-acl is invalid for the data source.",
                    "<ArgumentName>x-amz-acl</ArgumentName><ArgumentValue>" + escape(acl) + "</ArgumentValue>");
        }
        String sse = header(request, "x-amz-server-side-encryption");
        if (sse != null && sse.startsWith("aws:kms")) {
            return error(400, "InvalidArgument", "The encryption method specified is not supported",
                    "<ArgumentName>x-amz-server-side-encryption</ArgumentName><ArgumentValue>" + escape(sse)
                            + "</ArgumentValue>");
        }
        if (op == Operation.PUT_OBJECT && header(request, "If-None-Match") != null) {
            return notImplemented();
        }
        return null;
    }

    private static Response notImplemented() {
        return error(501, "NotImplemented", "A header you provided implies functionality that is not implemented", "")
                .toBuilder().header("Cache-Control", "no-store").build();
    }

    private Response reshape(Request request, Operation op, AccessPoint accessPoint, Response answer) {
        Response.ResponseBuilder b = answer.toBuilder();
        int status = answer.statusCode();
        String body = answer.body() == null ? "" : new String(answer.body(), StandardCharsets.UTF_8);
        String reshaped = body;

        if (!keepsPartsAndChecksums) {
            for (String name : new ArrayList<>(answer.headers().keySet())) {
                if (name.toLowerCase(Locale.ROOT).startsWith("x-amz-checksum-")) {
                    b.removeHeader(name);
                }
            }
            reshaped = CHECKSUM_ELEMENT.matcher(reshaped).replaceAll("");
            if (op == Operation.COMPLETE) {
                reshaped = MULTIPART_ETAG.matcher(reshaped).replaceAll("$1$2-1$3");
            }
            if ((op == Operation.UPLOAD_PART_COPY || op == Operation.LIST_PARTS) && status < 300) {
                reshaped = PLAIN_XML_ETAG.matcher(reshaped).replaceAll("<ETag>$1$2-1$3</ETag>");
            }
            if ((op == Operation.PUT_OBJECT || op == Operation.UPLOAD_PART) && status < 300) {
                String etag = header(answer, "ETag");
                if (etag != null && PLAIN_ETAG.matcher(etag).matches()) {
                    b.header("ETag", etag.substring(0, etag.length() - 1) + "-1\"");
                }
            }
        }
        if (op == Operation.COPY_OBJECT && status < 300) {
            reshaped = PLAIN_XML_ETAG.matcher(reshaped).replaceAll("<ETag>$1$2-1$3</ETag>");
        }
        if (status < 300 && op.writes()) {
            b.header("x-amz-server-side-encryption", SSE_FSX);
        }
        if (status < 300) {
            reshaped = BUCKET.matcher(reshaped).replaceAll(Matcher.quoteReplacement("<Bucket>" + accessPoint.alias()
                    + "</Bucket>"));
            reshaped = NAME.matcher(reshaped).replaceAll(Matcher.quoteReplacement("<Name>" + accessPoint.alias()
                    + "</Name>"));
        }
        if (status == 404 && reshaped.contains("<Code>NoSuchUpload</Code>")) {
            reshaped = UPLOAD_ID_ELEMENT.matcher(reshaped).replaceAll("");
        }
        String lastModified = header(answer, "Last-Modified");
        if (lastModified != null && status < 300) {
            b.header("Last-Modified", lastModified.replaceFirst(", 0(\\d) ", ", $1 "));
        }
        if (op == Operation.LIST_OBJECTS && status < 300 && reshaped.contains("<EncodingType>")) {
            throw new IllegalArgumentException("a url-encoded listing through an FSx access point is not captured;"
                    + " the mock will not guess it");
        }
        if (op == Operation.LIST_OBJECTS && status < 300) {
            String uncaptured = uncapturedListingText(reshaped);
            if (uncaptured != null) {
                throw new IllegalArgumentException("a listing through an FSx access point holding " + uncaptured
                        + " is not captured; the mock will not guess it");
            }
        }
        if (op == Operation.LIST_OBJECTS && status < 300 && !keepsPartsAndChecksums) {
            reshaped = fullPageTruncated(reshaped);
        }
        if (op == Operation.LIST_OBJECTS && status < 300) {
            reshaped = STORAGE_CLASS.matcher(reshaped).replaceAll("<StorageClass>" + storageClass + "</StorageClass>");
            reshaped = moveToEnd(reshaped, NEXT_TOKEN);
            reshaped = moveToEnd(reshaped, KEY_COUNT);
            reshaped = moveToEnd(reshaped, CONTINUATION_TOKEN);
            if (!keepsPartsAndChecksums) {
                reshaped = PLAIN_XML_ETAG.matcher(reshaped).replaceAll("<ETag>$1$2-1$3</ETag>");
            }
        }
        if (op == Operation.LIST_PARTS && status < 300) {
            String account = "<ID>" + accessPoint.accountId() + "</ID>";
            reshaped = INITIATOR.matcher(reshaped).replaceAll(Matcher.quoteReplacement("<Initiator>" + account
                    + "</Initiator>"));
            reshaped = OWNER.matcher(reshaped).replaceAll(Matcher.quoteReplacement("<Owner>" + account + "</Owner>"));
            reshaped = STORAGE_CLASS.matcher(reshaped).replaceAll("<StorageClass>" + storageClass + "</StorageClass>");
        }
        if (op == Operation.COMPLETE && status < 300) {
            reshaped = LOCATION_HOST.matcher(reshaped).replaceFirst(Matcher.quoteReplacement(
                    "<Location>https://" + accessPoint.alias() + ".s3." + accessPoint.region() + ".amazonaws.com/"));
            Matcher location = LOCATION.matcher(reshaped);
            if (location.find()) {
                reshaped = reshaped.substring(0, location.start()) + location.group().replace("%2F", "/")
                        + reshaped.substring(location.end());
            }
        }
        if (op.isObjectRead()) {
            if (status < 300 || status == 304) {
                b.header("x-amz-storage-class", storageClass);
            }
            if (status < 300) {
                b.header("x-amz-server-side-encryption", SSE_FSX);
            }
            if ("HEAD".equals(request.method()) && hasQuery(request, "partNumber")) {
                b.removeHeader("Content-Range");
            }
            if (status == 404 && "HEAD".equals(request.method())) {
                b.removeHeader("Content-Type").header("Content-Length", "0");
            }
            if (status == 404) {
                reshaped = KEY_ELEMENT.matcher(reshaped).replaceAll("");
            }
            if (status == 412 && !keepsPartsAndChecksums) {
                reshaped = lowerCaseCondition(reshaped);
            }
            if (status == 416 && reshaped.contains("<Code>InvalidRange</Code>")) {
                return error(416, "InvalidRange", "The requested range is not satisfiable",
                        "<ActualObjectSize>0</ActualObjectSize>");
            }
            if (status == 416 && keepsPartsAndChecksums && reshaped.contains("<Code>InvalidPartNumber</Code>")) {
                return error(416, "InvalidRange", "The requested range is not satisfiable",
                        "<ActualObjectSize>0</ActualObjectSize>");
            }
        } else if (status < 300) {
            if (op.answersXmlWithoutContentType()) {
                b.removeHeader("Content-Type");
            }
        }
        if (op == Operation.UPLOAD_PART_COPY && status == 412) {
            b.removeHeader("Content-Type").header("x-amz-server-side-encryption", SSE_FSX);
            reshaped = keepsPartsAndChecksums ? lowerCaseCondition(reshaped)
                    : CONDITION_ELEMENT.matcher(reshaped).replaceAll("");
        }
        if (op.isObjectRead() && status < 300) {
            reshaped = body;
        }
        if (!reshaped.equals(body)) {
            b.body(reshaped.getBytes(StandardCharsets.UTF_8));
        }
        return b.build();
    }

    private static String fullPageTruncated(String xml) {
        String keyCount = value(xml, KEY_COUNT);
        String maxKeys = value(xml, MAX_KEYS);
        if (keyCount == null || !keyCount.equals(maxKeys) || "0".equals(keyCount)
                || !xml.contains("<IsTruncated>false</IsTruncated>")) {
            return xml;
        }
        String last = lastPosition(xml);
        if (last == null) {
            return xml;
        }
        return xml.replace("<IsTruncated>false</IsTruncated>", "<IsTruncated>true</IsTruncated>")
                .replace("</ListBucketResult>", "<NextContinuationToken>"
                        + ListingPosition.continuationAfter(last) + "</NextContinuationToken></ListBucketResult>");
    }

    private static String lastPosition(String xml) {
        String key = lastText(xml, "<Contents><Key>");
        String prefix = lastText(xml, "<CommonPrefixes><Prefix>");
        if (key == null || prefix == null) {
            return key == null ? prefix : key;
        }
        return ListingPosition.UTF8_ORDER.compare(key, prefix) > 0 ? key : prefix;
    }

    private static String uncapturedListingText(String xml) {
        Matcher m = LISTING_TEXT.matcher(xml);
        while (m.find()) {
            String text = m.group(2);
            if (text.contains("&apos;") || text.contains("&quot;") || text.contains("&#")) {
                return "' or \" or a character reference";
            }
            for (int i = 0; i < text.length(); i += Character.charCount(text.codePointAt(i))) {
                int c = text.codePointAt(i);
                boolean noncharacter = (c >= 0xFDD0 && c <= 0xFDEF) || (c & 0xFFFE) == 0xFFFE;
                if (c < 0x20 || (c >= 0x7F && c <= 0x9F) || noncharacter) {
                    return String.format("U+%04X", c);
                }
            }
        }
        return null;
    }

    private static String lastText(String xml, String opening) {
        int at = xml.lastIndexOf(opening);
        if (at < 0) {
            return null;
        }
        int start = at + opening.length();
        String raw = xml.substring(start, xml.indexOf('<', start));
        return raw.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&amp;", "&");
    }

    private static String value(String xml, Pattern element) {
        Matcher m = element.matcher(xml);
        if (!m.find()) {
            return null;
        }
        String e = m.group();
        return e.substring(e.indexOf('>') + 1, e.lastIndexOf('<'));
    }

    private static String moveToEnd(String xml, Pattern element) {
        Matcher m = element.matcher(xml);
        if (!m.find()) {
            return xml;
        }
        String found = m.group();
        String without = xml.substring(0, m.start()) + xml.substring(m.end());
        return without.replace("</ListBucketResult>", found + "</ListBucketResult>");
    }

    private static String lowerCaseCondition(String xml) {
        Matcher m = CONDITION_ELEMENT.matcher(xml);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String value = m.group().substring("<Condition>".length(), m.group().length() - "</Condition>".length());
            m.appendReplacement(out, Matcher.quoteReplacement("<Condition>" + value.toLowerCase(Locale.ROOT)
                    + "</Condition>"));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static Request withoutAppendMd5(Request request) {
        if (header(request, "x-amz-te") == null) {
            return request;
        }
        CaseInsensitiveTreeMap<List<String>> headers = new CaseInsensitiveTreeMap<>();
        for (Map.Entry<String, List<String>> e : request.headers().entrySet()) {
            if (!"x-amz-te".equalsIgnoreCase(e.getKey())) {
                headers.put(e.getKey(), e.getValue());
            }
        }
        return request.toBuilder().headers(headers).build();
    }

    static boolean hasQuery(Request request, String name) {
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
    }

    private static String header(Response response, String name) {
        List<String> values = response.headers().get(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    private static String header(Request request, String name) {
        List<String> values = request.headers().get(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static Response error(int status, String code, String message, String extra) {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Error><Code>" + code + "</Code><Message>" + message
                + "</Message>" + extra + "<RequestId>MOCKSERVERMOCKREQID0</RequestId>"
                + "<HostId>aGVpbWRhbGwtbW9jay1pZC0yLXBsYWNlaG9sZGVy</HostId></Error>";
        return Response.builder().status(status)
                .header("Content-Type", "application/xml")
                .header("Server", "AmazonS3")
                .header("Date", "Mon, 01 Sep 2025 00:00:00 GMT")
                .header("x-amz-request-id", "MOCKSERVERMOCKREQID0")
                .header("x-amz-id-2", "aGVpbWRhbGwtbW9jay1pZC0yLXBsYWNlaG9sZGVyLXZhbHVl")
                .body(xml.getBytes(StandardCharsets.UTF_8))
                .build();
    }

    enum Operation {
        PUT_OBJECT, CREATE, UPLOAD_PART, UPLOAD_PART_COPY, COMPLETE, LIST_PARTS, COPY_OBJECT, OBJECT_READ,
        LIST_OBJECTS, OTHER;

        static Operation of(Request request) {
            String method = request.method();
            boolean uploadId = hasQuery(request, "uploadId");
            boolean copy = request.headers().containsKey("x-amz-copy-source");
            if ("PUT".equals(method)) {
                if (uploadId) {
                    return copy ? UPLOAD_PART_COPY : UPLOAD_PART;
                }
                if (hasQuery(request, "acl") || hasQuery(request, "tagging") || hasQuery(request, "retention")
                        || hasQuery(request, "legal-hold")) {
                    return OTHER;
                }
                return copy ? COPY_OBJECT : PUT_OBJECT;
            }
            if ("POST".equals(method)) {
                return hasQuery(request, "uploads") ? CREATE : uploadId ? COMPLETE : OTHER;
            }
            if ("GET".equals(method) || "HEAD".equals(method)) {
                if (hasQuery(request, "list-type")) {
                    return LIST_OBJECTS;
                }
                if (uploadId) {
                    return LIST_PARTS;
                }
                return readsTheObject(request) ? OBJECT_READ : OTHER;
            }
            return OTHER;
        }

        static boolean readsTheObject(Request request) {
            String path = request.path();
            int q = path.indexOf('?');
            String bare = q < 0 ? path : path.substring(0, q);
            if (bare.isEmpty() || "/".equals(bare)) {
                return false;
            }
            if (q < 0) {
                return true;
            }
            for (String pair : path.substring(q + 1).split("&")) {
                String k = pair.indexOf('=') < 0 ? pair : pair.substring(0, pair.indexOf('='));
                if (!k.equals("partNumber") && !k.equals("versionId") && !k.startsWith("response-")
                        && !k.startsWith("X-Amz-") && !k.equals("x-id")) {
                    return false;
                }
            }
            return true;
        }

        boolean writes() {
            return this == PUT_OBJECT || this == CREATE || this == UPLOAD_PART || this == UPLOAD_PART_COPY
                    || this == COMPLETE || this == COPY_OBJECT;
        }

        boolean writesAnObject() {
            return this == PUT_OBJECT;
        }

        boolean isObjectRead() {
            return this == OBJECT_READ;
        }

        boolean answersXmlWithoutContentType() {
            return this == COMPLETE || this == LIST_PARTS || this == LIST_OBJECTS || this == COPY_OBJECT
                    || this == UPLOAD_PART_COPY;
        }
    }
}
