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

package software.amazon.awssdk.http.auth.aws.internal.signer;

import static software.amazon.awssdk.utils.StringUtils.lowerCase;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import software.amazon.awssdk.annotations.Immutable;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.http.SdkHttpHeaders;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.auth.aws.internal.signer.util.SigningScratch;
import software.amazon.awssdk.http.auth.aws.signer.SignerConstant;
import software.amazon.awssdk.utils.LogSanitizer;
import software.amazon.awssdk.utils.Pair;
import software.amazon.awssdk.utils.StringUtils;
import software.amazon.awssdk.utils.Validate;
import software.amazon.awssdk.utils.http.SdkHttpUtils;
import software.amazon.awssdk.utils.internal.UriPathNormalizer;

/**
 * A class that represents a canonical request in AWS, as documented:
 * <p>
 * https://docs.aws.amazon.com/IAM/latest/UserGuide/create-signed-request.html#create-canonical-request
 * </p>
 */
@SdkInternalApi
@Immutable
public final class V4CanonicalRequest {
    private static final List<String> HEADERS_TO_IGNORE_IN_LOWER_CASE =
        Arrays.asList("connection", "x-amzn-trace-id", "user-agent", "expect", "transfer-encoding", "x-forwarded-for");
    private static final String REDACTED = "*****";
    private static final List<String> LOGGED_HEADERS_IN_LOWER_CASE =
        Arrays.asList("host", "x-amz-date", SignerConstant.X_AMZ_CONTENT_SHA256, "content-type", "content-length",
                      "content-encoding", SignerConstant.X_AMZ_DECODED_CONTENT_LENGTH);
    private static final List<String> LOGGED_QUERY_PARAMETERS =
        Arrays.asList(SignerConstant.X_AMZ_ALGORITHM, SignerConstant.X_AMZ_DATE, SignerConstant.X_AMZ_EXPIRES,
                      SignerConstant.X_AMZ_SIGNED_HEADERS);

    private final SdkHttpRequest request;
    private final SdkHttpRequest.Builder requestBuilder;
    private final String contentHash;
    private final Options options;

    // Compute these fields lazily when, and, if needed.
    private URI uri;
    private String canonicalUri;
    private SortedMap<String, List<String>> canonicalParams;
    private List<Pair<String, List<String>>> canonicalHeaders;
    private String canonicalQueryString;
    private String signedHeadersString;
    private String canonicalRequestString;

    /**
     * Create a canonical request.
     * <p>
     * Each parameter of a canonical request is set upon creation of this object.
     * <p>
     * To get such a parameter (i.e. the canonical request string), simply call the getter for that parameter (i.e.
     * getCanonicalRequestString())
     */
    public V4CanonicalRequest(SdkHttpRequest request, String contentHash, Options options) {
        this.request = Validate.paramNotNull(request, "request");
        this.requestBuilder = null;
        this.contentHash = contentHash;
        this.options = options;
    }

    /**
     * Create a canonical request that reads the request from a builder, so signing does not need to build an intermediate
     * request.
     * <p>
     * Each value is read from the builder when it is first needed, so it reflects the builder's state at that moment.
     * {@link DefaultV4RequestSigner} writes the canonical request with {@link #writeAndRetainCanonicalRequest} before it
     * returns, so the canonical request of a signing result is what was signed even after a signer adds headers to the
     * builder.
     */
    public V4CanonicalRequest(SdkHttpRequest.Builder requestBuilder, String contentHash, Options options) {
        this.request = null;
        this.requestBuilder = Validate.paramNotNull(requestBuilder, "requestBuilder");
        this.contentHash = contentHash;
        this.options = options;
    }

    /**
     * Get the string representing which headers are part of the signing process. Header names are separated by a semicolon.
     */
    public String getSignedHeadersString() {
        if (signedHeadersString == null) {
            signedHeadersString = getSignedHeadersString(canonicalHeaders());
        }
        return signedHeadersString;
    }

    /**
     * Get the canonical request string.
     */
    public String getCanonicalRequestString() {
        if (canonicalRequestString == null) {
            SigningScratch scratch = SigningScratch.acquire();
            try {
                canonicalRequestString = writeCanonicalRequest(scratch).toString();
            } finally {
                scratch.release();
            }
        }
        return canonicalRequestString;
    }

    /**
     * Writes the canonical request to the scratch text buffer and returns that buffer. The headers are canonicalized in
     * the scratch's header list, and the signed headers string is kept for {@link #getSignedHeadersString()}.
     */
    public StringBuilder writeCanonicalRequest(SigningScratch scratch) {
        collectCanonicalHeaders(headers(), scratch);
        if (signedHeadersString == null) {
            signedHeadersString = signedHeadersString(scratch);
        }
        String uriString = canonicalUri();
        String queryString = canonicalQueryString();

        StringBuilder result = scratch.text();
        result.append(method().toString()).append(SignerConstant.LINE_SEPARATOR)
              .append(uriString).append(SignerConstant.LINE_SEPARATOR)
              .append(queryString).append(SignerConstant.LINE_SEPARATOR);
        for (int i = 0; i < scratch.headerCount(); i++) {
            result.append(scratch.headerName(i)).append(':');
            List<String> values = scratch.headerValues(i);
            for (int j = 0; j < values.size(); j++) {
                addAndTrim(result, values.get(j));
                result.append(',');
            }
            result.setLength(result.length() - 1);
            result.append('\n');
        }
        result.append(SignerConstant.LINE_SEPARATOR)
              .append(signedHeadersString).append(SignerConstant.LINE_SEPARATOR)
              .append(contentHash);
        return result;
    }

    /**
     * Writes the canonical request like {@link #writeCanonicalRequest} and keeps it as the value of
     * {@link #getCanonicalRequestString()}, so later reads do not depend on later changes to the builder.
     */
    StringBuilder writeAndRetainCanonicalRequest(SigningScratch scratch) {
        StringBuilder result = writeCanonicalRequest(scratch);
        canonicalRequestString = result.toString();
        return result;
    }

    /**
     * Returns the canonical request for logging. Header values outside {@link #LOGGED_HEADERS_IN_LOWER_CASE} and query
     * parameter values outside {@link #LOGGED_QUERY_PARAMETERS} are replaced by a placeholder, and logged header values have
     * their control characters escaped.
     */
    String canonicalRequestForLogging() {
        SortedMap<String, List<String>> loggedParams = new TreeMap<>();
        canonicalQueryParams().forEach((name, values) -> {
            loggedParams.put(name, LOGGED_QUERY_PARAMETERS.contains(name) ? values
                                                                          : Collections.nCopies(values.size(), REDACTED));
        });

        StringBuilder result = new StringBuilder(256);
        result.append(method().toString()).append(SignerConstant.LINE_SEPARATOR)
              .append(canonicalUri()).append(SignerConstant.LINE_SEPARATOR);
        SdkHttpUtils.flattenQueryParameters(result, loggedParams);
        result.append(SignerConstant.LINE_SEPARATOR);
        List<Pair<String, List<String>>> headers = canonicalHeaders();
        for (int i = 0; i < headers.size(); i++) {
            Pair<String, List<String>> header = headers.get(i);
            result.append(header.left()).append(':');
            List<String> values = header.right();
            if (values.isEmpty()) {
                // Match the signed canonical request, which drops the separator of a header without values.
                result.setLength(result.length() - 1);
            } else if (LOGGED_HEADERS_IN_LOWER_CASE.contains(header.left())) {
                StringBuilder value = new StringBuilder();
                for (int j = 0; j < values.size(); j++) {
                    addAndTrim(value, values.get(j));
                    value.append(',');
                }
                value.setLength(value.length() - 1);
                result.append(LogSanitizer.escapeControlCharacters(value.toString()));
            } else {
                result.append(REDACTED);
            }
            result.append('\n');
        }
        result.append(SignerConstant.LINE_SEPARATOR)
              .append(getSignedHeadersString()).append(SignerConstant.LINE_SEPARATOR)
              .append(contentHash);
        return result.toString();
    }

    private SdkHttpMethod method() {
        return request != null ? request.method() : requestBuilder.method();
    }

    private String encodedPath() {
        if (request != null) {
            return request.encodedPath();
        }
        // Match the path DefaultSdkHttpFullRequest stores when the builder is built.
        String path = requestBuilder.encodedPath();
        if (StringUtils.isEmpty(path)) {
            return "";
        }
        return path.startsWith("/") ? path : "/" + path;
    }

    private URI uri() {
        if (uri == null) {
            uri = request != null ? request.getUri() : requestBuilder.build().getUri();
        }
        return uri;
    }

    private SdkHttpHeaders headers() {
        return request != null ? request : requestBuilder;
    }

    private SortedMap<String, List<String>> canonicalQueryParams() {
        if (canonicalParams == null) {
            if (request != null) {
                canonicalParams = request.numRawQueryParameters() == 0
                                  ? Collections.emptySortedMap()
                                  : getCanonicalQueryParams(request::forEachRawQueryParameter);
            } else {
                canonicalParams = requestBuilder.numRawQueryParameters() == 0
                                  ? Collections.emptySortedMap()
                                  : getCanonicalQueryParams(requestBuilder::forEachRawQueryParameter);
            }
        }
        return canonicalParams;
    }

    private List<Pair<String, List<String>>> canonicalHeaders() {
        if (canonicalHeaders == null) {
            canonicalHeaders = getCanonicalHeaders(headers());
        }
        return canonicalHeaders;
    }

    private String canonicalUri() {
        if (canonicalUri == null) {
            canonicalUri = getCanonicalUri();
        }
        return canonicalUri;
    }

    private String canonicalQueryString() {
        if (canonicalQueryString == null) {
            canonicalQueryString = getCanonicalQueryString(canonicalQueryParams());
        }
        return canonicalQueryString;
    }

    /**
     * Get the list of headers that are to be signed.
     * <p>
     * If calling from a site with the request object handy, this method should be used instead of passing the headers themselves,
     * as doing so creates a redundant copy.
     */
    public static List<Pair<String, List<String>>> getCanonicalHeaders(SdkHttpRequest request) {
        return getCanonicalHeaders((SdkHttpHeaders) request);
    }

    private static List<Pair<String, List<String>>> getCanonicalHeaders(SdkHttpHeaders headers) {
        List<Pair<String, List<String>>> result = new ArrayList<>(headers.numHeaders());

        // headers retrieved from the request are already sorted case-insensitively
        headers.forEachHeader((key, value) -> {
            String lowerCaseHeader = canonicalHeaderName(key);
            if (lowerCaseHeader != null) {
                result.add(Pair.of(lowerCaseHeader, value));
            }
        });

        result.sort(Comparator.comparing(Pair::left));

        return result;
    }

    /**
     * Adds the signed headers to the scratch header list, lowercased and sorted by name. This orders and filters headers
     * exactly as {@link #getCanonicalHeaders(SdkHttpRequest)} does.
     */
    private static void collectCanonicalHeaders(SdkHttpHeaders headers, SigningScratch scratch) {
        scratch.clearHeaders();
        headers.forEachHeader((key, value) -> {
            String lowerCaseHeader = canonicalHeaderName(key);
            if (lowerCaseHeader != null) {
                scratch.addHeader(lowerCaseHeader, value);
            }
        });
        scratch.sortHeaders();
    }

    private static String signedHeadersString(SigningScratch scratch) {
        StringBuilder headersString = scratch.text();
        for (int i = 0; i < scratch.headerCount(); i++) {
            if (i > 0) {
                headersString.append(';');
            }
            headersString.append(scratch.headerName(i));
        }
        return headersString.toString();
    }

    /**
     * Returns the lowercase name of a header that is signed, or null for a header that signing ignores.
     */
    private static String canonicalHeaderName(String headerName) {
        String lowerCaseHeader = lowerCase(headerName);
        return HEADERS_TO_IGNORE_IN_LOWER_CASE.contains(lowerCaseHeader) ? null : lowerCaseHeader;
    }

    /**
     * Get the list of headers that are to be signed. The supplied map of headers is expected to be sorted case-insensitively.
     */
    public static List<Pair<String, List<String>>> getCanonicalHeaders(Map<String, List<String>> headers) {
        List<Pair<String, List<String>>> result = new ArrayList<>(headers.size());

        headers.forEach((key, value) -> {
            String lowerCaseHeader = canonicalHeaderName(key);
            if (lowerCaseHeader != null) {
                result.add(Pair.of(lowerCaseHeader, value));
            }
        });

        result.sort(Comparator.comparing(Pair::left));

        return result;
    }

    /**
     * Get the string representing the headers that will be signed and their values. The input list is expected to be sorted
     * case-insensitively.
     * <p>
     * The output string will have header names as lower-case, sorted in alphabetical order, and followed by a colon.
     * <p>
     * Values are trimmed of any leading/trailing spaces, sequential spaces are converted to single space, and multiple values are
     * comma separated.
     * <p>
     * Each header-value pair is separated by a newline.
     */
    public static String getCanonicalHeadersString(List<Pair<String, List<String>>> canonicalHeaders) {
        StringBuilder result = new StringBuilder(canonicalHeadersMaxLength(canonicalHeaders));
        appendCanonicalHeaders(result, canonicalHeaders);
        return result.toString();
    }

    private static void appendCanonicalHeaders(StringBuilder result, List<Pair<String, List<String>>> canonicalHeaders) {
        for (int i = 0; i < canonicalHeaders.size(); i++) {
            Pair<String, List<String>> header = canonicalHeaders.get(i);
            result.append(header.left());
            result.append(':');
            List<String> values = header.right();
            for (int j = 0; j < values.size(); j++) {
                addAndTrim(result, values.get(j));
                result.append(',');
            }
            result.setLength(result.length() - 1);
            result.append('\n');
        }
    }

    /**
     * Returns the length of the canonical headers string before whitespace is trimmed from the values, which is an upper
     * bound on its actual length.
     */
    private static int canonicalHeadersMaxLength(List<Pair<String, List<String>>> canonicalHeaders) {
        int length = 0;
        for (int i = 0; i < canonicalHeaders.size(); i++) {
            Pair<String, List<String>> header = canonicalHeaders.get(i);
            // The name and ':', then each value and the ',' or '\n' after it
            length += header.left().length() + 1;
            List<String> values = header.right();
            for (int j = 0; j < values.size(); j++) {
                String value = values.get(j);
                length += (value == null ? 0 : value.length()) + 1;
            }
            if (values.isEmpty()) {
                length++;
            }
        }
        return length;
    }

    /**
     * Get the string representing which headers are part of the signing process. Header names are separated by a semicolon.
     */
    public static String getSignedHeadersString(List<Pair<String, List<String>>> canonicalHeaders) {
        int length = 0;
        for (int i = 0; i < canonicalHeaders.size(); i++) {
            length += canonicalHeaders.get(i).left().length() + 1;
        }
        StringBuilder headersString = new StringBuilder(length);
        for (int i = 0; i < canonicalHeaders.size(); i++) {
            headersString.append(canonicalHeaders.get(i).left()).append(';');
        }

        if (headersString.length() > 0) {
            headersString.setLength(headersString.length() - 1); // remove last semicolon
        }

        return headersString.toString();
    }

    /**
     * "The addAndTrim function removes excess white space before and after values, and converts sequential spaces to a single
     * space."
     * <p>
     * https://docs.aws.amazon.com/general/latest/gr/sigv4-create-canonical-request.html
     * <p>
     * The collapse-whitespace logic is equivalent to:
     * <pre>
     *     value.replaceAll("\\s+", " ")
     * </pre>
     * but does not create a Pattern object that needs to compile the match string; it also prevents us from having to make a
     * Matcher object as well.
     */
    private static void addAndTrim(StringBuilder result, String value) {
        if (StringUtils.isEmpty(value)) {
            return;
        }
        int valueLength = value.length();

        int start = 0;
        // Find first non-whitespace
        while (isWhiteSpace(value.charAt(start))) {
            ++start;
            if (start >= valueLength) {
                return;
            }
        }

        // Add things word-by-word
        int lastWordStart = start;
        boolean lastWasWhitespace = false;
        for (int i = start; i < valueLength; i++) {
            char c = value.charAt(i);

            if (isWhiteSpace(c)) {
                if (!lastWasWhitespace) {
                    // End of word, add word
                    result.append(value, lastWordStart, i);
                    lastWasWhitespace = true;
                }
            } else {
                if (lastWasWhitespace) {
                    // Start of new word, add space
                    result.append(' ');
                    lastWordStart = i;
                    lastWasWhitespace = false;
                }
            }
        }

        if (!lastWasWhitespace) {
            result.append(value, lastWordStart, valueLength);
        }
    }

    /**
     * Get the uri-encoded version of the absolute path component URL.
     * <p>
     * If the path is empty, a single-forward slash ('/') is returned.
     */
    private String getCanonicalUri() {
        String path = encodedPath();
        if (StringUtils.isEmpty(path) || "/".equals(path)) {
            return "/";
        }

        if (options.normalizePath) {
            path = UriPathNormalizer.normalizeAbsolutePath(uri().getRawPath());
        }

        if (options.doubleUrlEncode) {
            path = SdkHttpUtils.urlEncodeIgnoreSlashes(path);
        }

        if (!path.startsWith("/")) {
            path += "/";
        }

        // Normalization can leave a trailing slash at the end of the resource path,
        // even if the input path doesn't end with one. Example input: /foo/bar/.
        // Remove the trailing slash if the input path doesn't end with one.
        boolean trimTrailingSlash = options.normalizePath &&
                                    path.length() > 1 &&
                                    !uri().getPath().endsWith("/") &&
                                    path.charAt(path.length() - 1) == '/';

        if (trimTrailingSlash) {
            path = path.substring(0, path.length() - 1);
        }
        return path;
    }

    /**
     * Get the sorted map of query parameters that are to be signed.
     */
    private static SortedMap<String, List<String>> getCanonicalQueryParams(
        Consumer<BiConsumer<? super String, ? super List<String>>> forEachRawQueryParameter) {
        SortedMap<String, List<String>> sorted = new TreeMap<>();

        // Signing protocol expects the param values also to be sorted after url
        // encoding in addition to sorted parameter names.
        forEachRawQueryParameter.accept((key, values) -> {
            if (StringUtils.isEmpty(key)) {
                // Do not sign empty keys.
                return;
            }

            String encodedParamName = SdkHttpUtils.urlEncode(key);

            List<String> encodedValues = new ArrayList<>(values.size());
            for (String value : values) {
                String encodedValue = SdkHttpUtils.urlEncode(value);

                // Null values should be treated as empty for the purposes of signing, not missing.
                // For example "?foo=" instead of "?foo".
                String signatureFormattedEncodedValue = encodedValue == null ? "" : encodedValue;

                encodedValues.add(signatureFormattedEncodedValue);
            }
            Collections.sort(encodedValues);
            sorted.put(encodedParamName, encodedValues);

        });
        return sorted;
    }

    /**
     * Get the string representing query string parameters. Parameters are URL-encoded and separated by an ampersand.
     * <p>
     * Reserved characters are percent-encoded, names and values are encoded separately and empty parameters have an equals-sign
     * appended before encoding.
     * <p>
     * After encoding, parameters are sorted alphabetically by key name.
     * <p>
     * If no query string is given, an empty string ("") is returned.
     */
    private static String getCanonicalQueryString(SortedMap<String, List<String>> canonicalParams) {
        if (canonicalParams.isEmpty()) {
            return "";
        }
        StringBuilder stringBuilder = new StringBuilder(512);
        SdkHttpUtils.flattenQueryParameters(stringBuilder, canonicalParams);
        return stringBuilder.toString();
    }

    private static boolean isWhiteSpace(char ch) {
        switch (ch) {
            case ' ':
            case '\t':
            case '\n':
            case '\u000b':
            case '\r':
            case '\f':
                return true;
            default:
                return false;
        }
    }

    /**
     * A class for representing options used when creating a {@link V4CanonicalRequest}
     */
    public static class Options {
        final boolean doubleUrlEncode;
        final boolean normalizePath;

        public Options(boolean doubleUrlEncode, boolean normalizePath) {
            this.doubleUrlEncode = doubleUrlEncode;
            this.normalizePath = normalizePath;
        }
    }
}
