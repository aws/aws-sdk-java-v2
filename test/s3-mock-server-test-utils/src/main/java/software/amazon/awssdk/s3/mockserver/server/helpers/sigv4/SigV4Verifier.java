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

package software.amazon.awssdk.s3.mockserver.server.helpers.sigv4;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.HeaderOctets;
import software.amazon.awssdk.s3.mockserver.server.HttpRequestHead;
import software.amazon.awssdk.utils.BinaryUtils;

public final class SigV4Verifier {

    public static final String ALGORITHM = "AWS4-HMAC-SHA256";

    private static final Pattern AUTHORIZATION = Pattern.compile("^" + ALGORITHM
            + " Credential=([^/,\\s]+)/(\\d{8})/([^/,\\s]+)/([^/,\\s]+)/aws4_request,\\s*SignedHeaders=([^,\\s]+),\\s*"
            + "Signature=([0-9a-f]{64})\\s*$");
    private static final Pattern AMZ_DATE = Pattern.compile("\\d{8}T\\d{6}Z");
    private static final Pattern WHITESPACE = Pattern.compile("[ \\t\\n\\x0B\\f\\r]+");

    private final AwsCredentialsProvider credentials;

    private SigV4Verifier(AwsCredentialsProvider credentials) {
        this.credentials = Objects.requireNonNull(credentials, "credentials");
    }

    public static SigV4Verifier of(AwsCredentialsProvider credentials) {
        return new SigV4Verifier(credentials);
    }

    public enum Outcome {
        VERIFIED,
        NOT_SIGV4,
        QUERY_SIGNED,
        MALFORMED,
        UNKNOWN_ACCESS_KEY,
        SIGNATURE_MISMATCH
    }

    public static final class Verdict {
        private final Outcome outcome;
        private final String detail;
        private final String canonicalRequest;

        Verdict(Outcome outcome, String detail, String canonicalRequest) {
            this.outcome = outcome;
            this.detail = detail;
            this.canonicalRequest = canonicalRequest;
        }

        public Outcome outcome() {
            return outcome;
        }

        public String detail() {
            return detail;
        }

        public String canonicalRequest() {
            return canonicalRequest;
        }

        @Override
        public String toString() {
            return "Verdict[outcome=" + outcome + ", detail=" + detail + "]";
        }
    }

    public Verdict verify(HttpRequestHead request) {
        return verify(request, Collections.<String, String>emptyMap());
    }

    public Verdict verify(HttpRequestHead request, Map<String, String> replaced) {
        String path = request.path();
        int q = path.indexOf('?');
        String query = q < 0 ? capturedQuery(request) : path.substring(q + 1);
        if (query.contains("X-Amz-Algorithm=" + ALGORITHM)) {
            return new Verdict(Outcome.QUERY_SIGNED, "a presigned SigV4 request", null);
        }
        String authorization = single(request, "Authorization");
        if (authorization == null || !authorization.startsWith(ALGORITHM + " ")) {
            return new Verdict(Outcome.NOT_SIGV4, "no " + ALGORITHM + " Authorization header", null);
        }
        Matcher auth = AUTHORIZATION.matcher(authorization);
        if (!auth.matches()) {
            return new Verdict(Outcome.MALFORMED, "the Authorization header cannot be read: " + authorization, null);
        }
        String accessKeyId = auth.group(1);
        String date = auth.group(2);
        String region = auth.group(3);
        String service = auth.group(4);
        List<String> signedHeaders = splitSignedHeaders(auth.group(5));
        String signature = auth.group(6);
        Map<String, String> replacements = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Map.Entry<String, String> entry : replaced.entrySet()) {
            if (entry.getValue() == null) {
                return new Verdict(Outcome.MALFORMED, "replaced header " + entry.getKey() + " has no value", null);
            }
            if (replacements.put(entry.getKey(), entry.getValue()) != null) {
                return new Verdict(Outcome.MALFORMED, "replaced header " + entry.getKey() + " is named twice", null);
            }
        }
        for (String name : replacements.keySet()) {
            if (!signedHeaders.contains(name.toLowerCase(Locale.ROOT))) {
                return new Verdict(Outcome.MALFORMED, name + " is not a signed header", null);
            }
        }
        String payloadHash = single(request, "x-amz-content-sha256");
        if (payloadHash == null) {
            return new Verdict(Outcome.MALFORMED, "no x-amz-content-sha256 header", null);
        }
        String amzDate = single(request, "x-amz-date");
        if (amzDate == null || !AMZ_DATE.matcher(amzDate).matches() || !amzDate.startsWith(date)) {
            return new Verdict(Outcome.MALFORMED, "x-amz-date " + amzDate + " is not on the credential's date " + date,
                    null);
        }
        AwsCredentials known = credentials.resolveCredentials();
        if (!known.accessKeyId().equals(accessKeyId)) {
            return new Verdict(Outcome.UNKNOWN_ACCESS_KEY, "signed by access key " + accessKeyId, null);
        }
        String canonicalRequest;
        byte[] canonicalBytes;
        try {
            canonicalRequest = canonicalRequest(request, q < 0 ? path : path.substring(0, q), query, signedHeaders,
                    payloadHash, replacements);
            canonicalBytes = HeaderOctets.toBytes(canonicalRequest);
        } catch (IllegalArgumentException e) {
            return new Verdict(Outcome.MALFORMED, e.getMessage(), null);
        }
        String scope = date + "/" + region + "/" + service + "/aws4_request";
        String stringToSign = ALGORITHM + "\n" + amzDate + "\n" + scope + "\n" + BinaryUtils.toHex(sha256(canonicalBytes));
        byte[] key = hmacSha256(("AWS4" + known.secretAccessKey()).getBytes(StandardCharsets.UTF_8), date);
        key = hmacSha256(key, region);
        key = hmacSha256(key, service);
        key = hmacSha256(key, "aws4_request");
        String expected = BinaryUtils.toHex(hmacSha256(key, stringToSign));
        boolean valid = MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                signature.getBytes(StandardCharsets.US_ASCII));
        return new Verdict(valid ? Outcome.VERIFIED : Outcome.SIGNATURE_MISMATCH,
                valid ? "verified" : "the signature does not match the request", canonicalRequest);
    }

    private static String canonicalRequest(HttpRequestHead request, String uri, String query, List<String> signedHeaders,
                                           String payloadHash, Map<String, String> replacements) {
        StringBuilder canonical = new StringBuilder();
        canonical.append(request.method()).append('\n');
        canonical.append(uri.isEmpty() ? "/" : uri).append('\n');
        canonical.append(canonicalQuery(query)).append('\n');
        for (String header : signedHeaders) {
            List<String> values = replacements.containsKey(header)
                    ? Collections.singletonList(replacements.get(header))
                    : request.headers().get(header);
            if (values == null || values.isEmpty()) {
                throw new IllegalArgumentException("signed header " + header + " is not in the request");
            }
            List<String> trimmed = new ArrayList<>();
            for (String value : values) {
                trimmed.add(WHITESPACE.matcher(trimSigV4Whitespace(value)).replaceAll(" "));
            }
            canonical.append(header).append(':').append(String.join(",", trimmed)).append('\n');
        }
        canonical.append('\n').append(String.join(";", signedHeaders)).append('\n');
        canonical.append(payloadHash);
        return canonical.toString();
    }

    private static String capturedQuery(HttpRequestHead request) {
        if (!(request instanceof CapturedRequest)) {
            return "";
        }
        List<String> pairs = new ArrayList<>();
        for (Map.Entry<String, List<String>> parameter : ((CapturedRequest) request).queryParameters().entrySet()) {
            for (String value : parameter.getValue()) {
                pairs.add(parameter.getKey() + "=" + value);
            }
        }
        return String.join("&", pairs);
    }

    private static String canonicalQuery(String query) {
        if (query.isEmpty()) {
            return "";
        }
        List<String[]> pairs = new ArrayList<>();
        for (String parameter : query.split("&")) {
            if (parameter.isEmpty()) {
                continue;
            }
            int eq = parameter.indexOf('=');
            pairs.add(eq < 0 ? new String[] {uriEncode(percentDecode(parameter)), ""}
                             : new String[] {uriEncode(percentDecode(parameter.substring(0, eq))),
                                             uriEncode(percentDecode(parameter.substring(eq + 1)))});
        }
        pairs.sort((a, b) -> {
            int byName = a[0].compareTo(b[0]);
            return byName != 0 ? byName : a[1].compareTo(b[1]);
        });
        List<String> joined = new ArrayList<>();
        for (String[] pair : pairs) {
            joined.add(pair[0] + "=" + pair[1]);
        }
        return String.join("&", joined);
    }

    private static String trimSigV4Whitespace(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isSigV4Whitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && isSigV4Whitespace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isSigV4Whitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == 0x0B || c == '\f' || c == '\r';
    }

    private static byte[] percentDecode(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length() && Character.digit(s.charAt(i + 1), 16) >= 0
                    && Character.digit(s.charAt(i + 2), 16) >= 0) {
                out.write(Integer.parseInt(s.substring(i + 1, i + 3), 16));
                i += 2;
            } else {
                out.write(HeaderOctets.toBytes(String.valueOf(c))[0]);
            }
        }
        return out.toByteArray();
    }

    private static String uriEncode(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) {
            int c = b & 0xff;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_'
                    || c == '.' || c == '~') {
                out.append((char) c);
            } else {
                out.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
                        .append(Character.toUpperCase(Character.forDigit(c & 0xf, 16)));
            }
        }
        return out.toString();
    }

    private static List<String> splitSignedHeaders(String signedHeaders) {
        List<String> names = new ArrayList<>();
        for (String header : signedHeaders.split(";")) {
            names.add(header.toLowerCase(Locale.ROOT));
        }
        return Collections.unmodifiableList(names);
    }

    private static String single(HttpRequestHead request, String name) {
        List<String> values = request.headers().get(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("the JDK does not offer SHA-256", e);
        }
    }

    private static byte[] hmacSha256(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("the JDK does not offer HmacSHA256", e);
        }
    }
}
