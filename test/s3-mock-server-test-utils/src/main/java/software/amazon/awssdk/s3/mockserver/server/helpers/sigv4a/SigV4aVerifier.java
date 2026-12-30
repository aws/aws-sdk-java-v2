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

package software.amazon.awssdk.s3.mockserver.server.helpers.sigv4a;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.s3.mockserver.server.Request;
import software.amazon.awssdk.utils.BinaryUtils;

public final class SigV4aVerifier {

    public static final String ALGORITHM = "AWS4-ECDSA-P256-SHA256";
    public static final String REGION_SET_HEADER = "x-amz-region-set";

    private static final String STREAMING_SIGNED_PREFIX = "STREAMING-AWS4-ECDSA-P256-SHA256-PAYLOAD";
    private static final Pattern AUTHORIZATION = Pattern.compile("^" + ALGORITHM
            + " Credential=([^/,\\s]+)/(\\d{8})/([^/,\\s]+)/aws4_request,\\s*SignedHeaders=([^,\\s]+),\\s*"
            + "Signature=((?:[0-9a-fA-F]{2})+)\\s*$");
    private static final Pattern AMZ_DATE = Pattern.compile("\\d{8}T\\d{6}Z");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private final AwsCredentialsProvider credentials;
    private final Map<String, ECPublicKey> keys = new ConcurrentHashMap<>();

    private SigV4aVerifier(AwsCredentialsProvider credentials) {
        this.credentials = Objects.requireNonNull(credentials, "credentials");
    }

    public static SigV4aVerifier of(AwsCredentialsProvider credentials) {
        return new SigV4aVerifier(credentials);
    }

    public enum Outcome {
        VERIFIED,
        NOT_SIGV4A,
        QUERY_SIGNED,
        MALFORMED,
        UNKNOWN_ACCESS_KEY,
        REGION_SET_NOT_SIGNED,
        STREAMING_SIGNED_PAYLOAD,
        SIGNATURE_MISMATCH
    }

    public static final class Verdict {
        private final Outcome outcome;
        private final String detail;
        private final String canonicalRequest;
        private final String stringToSign;

        Verdict(Outcome outcome, String detail, String canonicalRequest, String stringToSign) {
            this.outcome = outcome;
            this.detail = detail;
            this.canonicalRequest = canonicalRequest;
            this.stringToSign = stringToSign;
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

        public String stringToSign() {
            return stringToSign;
        }

        @Override
        public String toString() {
            return "Verdict[outcome=" + outcome + ", detail=" + detail + "]";
        }
    }

    public Verdict verify(Request request) {
        String path = request.path();
        int q = path.indexOf('?');
        String query = q < 0 ? "" : path.substring(q + 1);
        if (query.contains("X-Amz-Algorithm=" + ALGORITHM)) {
            return new Verdict(Outcome.QUERY_SIGNED, "a presigned SigV4A request", null, null);
        }
        String authorization = single(request, "Authorization");
        if (authorization == null || !authorization.startsWith(ALGORITHM + " ")) {
            return new Verdict(Outcome.NOT_SIGV4A, "no " + ALGORITHM + " Authorization header", null, null);
        }
        Matcher auth = AUTHORIZATION.matcher(authorization);
        if (!auth.matches()) {
            return new Verdict(Outcome.MALFORMED, "the Authorization header cannot be read: " + authorization, null,
                    null);
        }
        String accessKeyId = auth.group(1);
        String scope = auth.group(2) + "/" + auth.group(3) + "/aws4_request";
        List<String> signedHeaders = splitSignedHeaders(auth.group(4));
        String signature = auth.group(5);
        if (!"s3".equals(auth.group(3))) {
            return new Verdict(Outcome.MALFORMED, "the credential scope names service " + auth.group(3) + ", not s3",
                    null, null);
        }
        if (!signedHeaders.contains("host")) {
            return new Verdict(Outcome.MALFORMED, "host is not a signed header", null, null);
        }
        if (!signedHeaders.contains(REGION_SET_HEADER) || single(request, REGION_SET_HEADER) == null) {
            return new Verdict(Outcome.REGION_SET_NOT_SIGNED, REGION_SET_HEADER + " is not a signed header", null,
                    null);
        }
        String payloadHash = single(request, "x-amz-content-sha256");
        if (payloadHash == null) {
            return new Verdict(Outcome.MALFORMED, "no x-amz-content-sha256 header", null, null);
        }
        if (payloadHash.startsWith(STREAMING_SIGNED_PREFIX)) {
            return new Verdict(Outcome.STREAMING_SIGNED_PAYLOAD, "a body signed chunk by chunk (" + payloadHash + ")",
                    null, null);
        }
        String amzDate = single(request, "x-amz-date");
        if (amzDate == null || !AMZ_DATE.matcher(amzDate).matches() || !amzDate.startsWith(auth.group(2))) {
            return new Verdict(Outcome.MALFORMED, "x-amz-date " + amzDate + " is not on the credential's date "
                    + auth.group(2), null, null);
        }
        AwsCredentials known = credentials.resolveCredentials();
        if (!known.accessKeyId().equals(accessKeyId)) {
            return new Verdict(Outcome.UNKNOWN_ACCESS_KEY, "signed by access key " + accessKeyId, null, null);
        }
        String canonicalRequest;
        try {
            canonicalRequest = canonicalRequest(request, q < 0 ? path : path.substring(0, q), query, signedHeaders,
                    payloadHash);
        } catch (IllegalArgumentException e) {
            return new Verdict(Outcome.MALFORMED, e.getMessage(), null, null);
        }
        String stringToSign = ALGORITHM + "\n" + amzDate + "\n" + scope + "\n"
                + BinaryUtils.toHex(sha256(canonicalRequest.getBytes(StandardCharsets.UTF_8)));
        boolean valid;
        try {
            Signature ecdsa = Signature.getInstance("SHA256withECDSA");
            ecdsa.initVerify(keys.computeIfAbsent(accessKeyId + "\n" + known.secretAccessKey(),
                k -> P256.publicKey(privateKey(accessKeyId, known.secretAccessKey()))));
            ecdsa.update(stringToSign.getBytes(StandardCharsets.UTF_8));
            valid = ecdsa.verify(BinaryUtils.fromHex(signature));
        } catch (java.security.SignatureException e) {
            valid = false;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("the JDK could not run SHA256withECDSA", e);
        }
        return new Verdict(valid ? Outcome.VERIFIED : Outcome.SIGNATURE_MISMATCH,
                valid ? "verified" : "the signature does not match the request", canonicalRequest, stringToSign);
    }

    static BigInteger privateKey(String accessKeyId, String secretAccessKey) {
        byte[] inputKey = ("AWS4A" + secretAccessKey).getBytes(StandardCharsets.UTF_8);
        byte[] label = ALGORITHM.getBytes(StandardCharsets.UTF_8);
        byte[] akid = accessKeyId.getBytes(StandardCharsets.UTF_8);
        BigInteger nMinusTwo = P256.N.subtract(BigInteger.valueOf(2));
        for (int counter = 1; counter <= 254; counter++) {
            ByteBuffer fixed = ByteBuffer.allocate(4 + label.length + 1 + akid.length + 1 + 4);
            fixed.putInt(1).put(label).put((byte) 0).put(akid).put((byte) counter).putInt(256);
            BigInteger c = new BigInteger(1, hmacSha256(inputKey, fixed.array()));
            if (c.compareTo(nMinusTwo) <= 0) {
                return c.add(BigInteger.ONE);
            }
        }
        throw new IllegalStateException("no SigV4A key in 254 counter values");
    }

    private static String canonicalRequest(Request request, String uri, String query, List<String> signedHeaders,
                                           String payloadHash) {
        StringBuilder canonical = new StringBuilder();
        canonical.append(request.method()).append('\n');
        canonical.append(uri.isEmpty() ? "/" : uri).append('\n');
        canonical.append(canonicalQuery(query)).append('\n');
        for (String name : signedHeaders) {
            List<String> values = request.headers().get(name);
            if (values == null || values.isEmpty()) {
                throw new IllegalArgumentException("signed header " + name + " is not in the request");
            }
            List<String> trimmed = new ArrayList<>();
            for (String value : values) {
                trimmed.add(WHITESPACE.matcher(value.trim()).replaceAll(" "));
            }
            canonical.append(name).append(':').append(String.join(",", trimmed)).append('\n');
        }
        canonical.append('\n').append(String.join(";", signedHeaders)).append('\n');
        canonical.append(payloadHash);
        return canonical.toString();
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

    private static String percentDecode(String s) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length() && isHex(s.charAt(i + 1))
                    && isHex(s.charAt(i + 2))) {
                out.write(Integer.parseInt(s.substring(i + 1, i + 3), 16));
                i += 2;
            } else {
                byte[] bytes = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                out.write(bytes, 0, bytes.length);
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static boolean isHex(char c) {
        return Character.digit(c, 16) >= 0;
    }

    private static String uriEncode(String s) {
        StringBuilder out = new StringBuilder();
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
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
        for (String name : signedHeaders.split(";")) {
            names.add(name.toLowerCase(Locale.ROOT));
        }
        return Collections.unmodifiableList(names);
    }

    private static String single(Request request, String name) {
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

    private static byte[] hmacSha256(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("the JDK does not offer HmacSHA256", e);
        }
    }
}
