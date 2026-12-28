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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.auth.aws.internal.signer.util.SigningScratch;
import software.amazon.awssdk.utils.Pair;
import software.amazon.awssdk.utils.ToString;

/**
 * Tests how canonical resource paths are created including normalization
 */
public class V4CanonicalRequestTest {
    public static Iterable<TestCase> data() {
        return Arrays.asList(
            // Handling slash
            tc("Empty path -> (initial) slash added", "", "/"),
            tc("Slash -> unchanged", "/", "/"),
            tc("Single segment with initial slash -> unchanged", "/foo", "/foo"),
            tc("Single segment no slash -> slash prepended", "foo", "/foo"),
            tc("Multiple segments -> unchanged", "/foo/bar", "/foo/bar"),
            tc("Multiple segments with trailing slash -> unchanged", "/foo/bar/", "/foo/bar/"),

            // Double URL encoding
            tc("Multiple segments, urlEncoded slash -> encodes percent", "/foo%2Fbar", "/foo%252Fbar", true, true),

            // No double-url-encoding + normalization
            tc("Single segment, dot -> should remove dot", "/.", "/"),
            tc("Single segment, double dot -> unchanged", "/..", "/.."),
            tc("Multiple segments with dot -> should remove dot", "/foo/./bar", "/foo/bar"),
            tc("Multiple segments with ending dot -> should remove dot and trailing slash", "/foo/bar/.", "/foo/bar"),
            tc("Multiple segments with dots -> should remove dots and preceding segment", "/foo/bar/../baz", "/foo/baz"),
            tc("First segment has colon -> unchanged, url encoded first", "foo:/bar", "/foo%3A/bar", true, true),

            // Double-url-encoding + normalization
            tc("Multiple segments, urlEncoded slash -> encodes percent", "/foo%2F.%2Fbar", "/foo%252F.%252Fbar", true, true),

            // Double-url-encoding + no normalization
            tc("No url encode, Multiple segments with dot -> unchanged", "/foo/./bar", "/foo/./bar", false, false),
            tc("Multiple segments with dots -> unchanged", "/foo/bar/../baz", "/foo/bar/../baz", false, false)
        );
    }

    private static TestCase tc(String name, String path, String expectedPath) {
        return new TestCase(name, path, expectedPath, false, true);
    }

    private static TestCase tc(String name, String path, String expectedPath, boolean urlEncode, boolean normalizePath) {
        return new TestCase(name, path, expectedPath, urlEncode, normalizePath);
    }

    @ParameterizedTest
    @MethodSource("data")
    public void verifyNormalizedPath(TestCase tc) {
        String canonicalRequest = tc.canonicalRequest.getCanonicalRequestString();
        String[] requestParts = canonicalRequest.split("\\n");
        String canonicalPath = requestParts[1];
        assertEquals(tc.expectedPath, canonicalPath);
    }

    private static Stream<Arguments> builderCases() {
        List<String> paths = Arrays.asList(null, "", "/", "foo", "/foo", "foo/bar", "/foo/./bar", "/foo/bar/../baz",
                                           "/foo/bar/.", "/foo%2Fbar", "foo:/bar", "/a%20b/", "//double//slash");
        List<Arguments> cases = new ArrayList<>();
        for (String path : paths) {
            for (boolean doubleUrlEncode : new boolean[] {true, false}) {
                for (boolean normalizePath : new boolean[] {true, false}) {
                    cases.add(Arguments.of(path, doubleUrlEncode, normalizePath));
                }
            }
        }
        return cases.stream();
    }

    @ParameterizedTest
    @MethodSource("builderCases")
    void builderCanonicalRequest_matchesBuiltRequestCanonicalRequest(String path, boolean doubleUrlEncode,
                                                                   boolean normalizePath) {
        SdkHttpRequest.Builder builder = SdkHttpRequest.builder()
                                                       .protocol("https")
                                                       .host("localhost")
                                                       .port(8443)
                                                       .encodedPath(path)
                                                       .method(SdkHttpMethod.POST)
                                                       .putRawQueryParameter("b", "2")
                                                       .putRawQueryParameter("a", Arrays.asList("y", null, "x"))
                                                       .putHeader("Host", "localhost:8443")
                                                       .putHeader("X-Multi", Arrays.asList("  one  two ", "three"))
                                                       .putHeader("User-Agent", "ignored");
        V4CanonicalRequest.Options options = new V4CanonicalRequest.Options(doubleUrlEncode, normalizePath);

        V4CanonicalRequest fromBuilder = new V4CanonicalRequest(builder, "sha-256", options);
        V4CanonicalRequest fromRequest = new V4CanonicalRequest(builder.build(), "sha-256", options);

        assertEquals(fromRequest.getCanonicalRequestString(), fromBuilder.getCanonicalRequestString());
        assertEquals(fromRequest.getSignedHeadersString(), fromBuilder.getSignedHeadersString());
    }

    @Test
    void writeCanonicalRequest_nonAsciiHeaderNames_ordersHeadersLikeGetCanonicalHeaders() {
        SdkHttpRequest.Builder builder = SdkHttpRequest.builder()
                                                       .protocol("https")
                                                       .host("localhost")
                                                       .method(SdkHttpMethod.GET)
                                                       .putHeader("Host", "localhost");
        for (int i = 0; i < 24; i++) {
            builder.putHeader(String.format("X-%c%02d", i % 2 == 0 ? '\u0131' : 'I', i), "interleaved-" + i);
        }
        for (int bits = 0; bits < 16; bits++) {
            StringBuilder name = new StringBuilder("x-");
            for (int c = 0; c < 4; c++) {
                name.append(((bits >>> c) & 1) == 0 ? '\u017f' : 'T');
            }
            builder.putHeader(name.toString(), Arrays.asList("reversed-" + bits, "second"));
        }
        SdkHttpRequest request = builder.build();

        List<Pair<String, List<String>>> expected = V4CanonicalRequest.getCanonicalHeaders(request);
        List<Pair<String, List<String>>> actual = new ArrayList<>();
        SigningScratch scratch = SigningScratch.acquire();
        try {
            new V4CanonicalRequest(request, "sha-256", new V4CanonicalRequest.Options(true, true))
                .writeCanonicalRequest(scratch);
            for (int i = 0; i < scratch.headerCount(); i++) {
                actual.add(Pair.of(scratch.headerName(i), scratch.headerValues(i)));
            }
        } finally {
            scratch.release();
        }

        assertEquals(41, expected.size());
        assertEquals(expected, actual);
    }

    @Test
    void getSignedHeadersString_beforeAndAfterCanonicalRequest_isSame() {
        SdkHttpRequest request = SdkHttpRequest.builder()
                                               .protocol("https")
                                               .host("localhost")
                                               .method(SdkHttpMethod.GET)
                                               .putHeader("Host", "localhost")
                                               .putHeader("X-Amz-Date", "20130524T000000Z")
                                               .putHeader("Content-Type", "text/plain")
                                               .build();
        V4CanonicalRequest.Options options = new V4CanonicalRequest.Options(true, true);
        V4CanonicalRequest signedHeadersFirst = new V4CanonicalRequest(request, "sha-256", options);
        V4CanonicalRequest canonicalFirst = new V4CanonicalRequest(request, "sha-256", options);

        String signedHeaders = signedHeadersFirst.getSignedHeadersString();
        canonicalFirst.getCanonicalRequestString();

        assertEquals("content-type;host;x-amz-date", signedHeaders);
        assertEquals(signedHeaders, canonicalFirst.getSignedHeadersString());
        assertEquals(canonicalFirst.getCanonicalRequestString(), signedHeadersFirst.getCanonicalRequestString());
    }

    @Test
    public void canonicalRequest_WithForbiddenHeaders_shouldExcludeForbidden() {
        SdkHttpRequest request = SdkHttpRequest.builder()
                                               .protocol("https")
                                               .host("localhost")
                                               .method(SdkHttpMethod.PUT)
                                               .putHeader("foo", "bar")
                                               .putHeader("x-amzn-trace-id", "wontBePresent")
                                               .putHeader("Transfer-Encoding", "wontBePresent")
                                               .putHeader("X-Forwarded-For", "wontBePresent")
                                               .build();
        V4CanonicalRequest cr = new V4CanonicalRequest(request, "sha-256",
                                                       new V4CanonicalRequest.Options(true,
                                                                                      true));

        assertEquals("PUT\n/\n\nfoo:bar\n\nfoo\nsha-256", cr.getCanonicalRequestString());
    }

    @Test
    public void canonicalRequest_WithMultiValueHeaders_shouldCommaSeparateValues() {
        SdkHttpRequest request = SdkHttpRequest.builder()
                                               .protocol("https")
                                               .host("localhost")
                                               .method(SdkHttpMethod.PUT)
                                               .appendHeader("foo", "bar")
                                               .appendHeader("foo", "baz")
                                               .build();
        V4CanonicalRequest cr = new V4CanonicalRequest(request, "sha-256",
                                                       new V4CanonicalRequest.Options(true,
                                                                                      true));

        assertEquals("PUT\n/\n\nfoo:bar,baz\n\nfoo\nsha-256", cr.getCanonicalRequestString());
    }

    @Test
    public void canonicalRequest_withSpacedHeaders_shouldStripWhitespace() {
        SdkHttpRequest request = SdkHttpRequest.builder()
                                               .protocol("https")
                                               .host("localhost")
                                               .method(SdkHttpMethod.PUT)
                                               .putHeader("foo", " bar       baz ")
                                               .build();
        V4CanonicalRequest cr = new V4CanonicalRequest(request, "sha-256",
                                                       new V4CanonicalRequest.Options(true,
                                                                                      true));

        assertEquals("PUT\n/\n\nfoo:bar baz\n\nfoo\nsha-256", cr.getCanonicalRequestString());
    }

    @Test
    void getCanonicalRequestString_withMultiValuedAndSpacedHeaders_matchesCanonicalHeadersString() {
        SdkHttpRequest request = SdkHttpRequest.builder()
                                               .protocol("https")
                                               .host("localhost")
                                               .method(SdkHttpMethod.POST)
                                               .encodedPath("/foo/bar")
                                               .putRawQueryParameter("b", "2")
                                               .putRawQueryParameter("a", Arrays.asList("y", "x"))
                                               .putHeader("Host", "localhost")
                                               .putHeader("X-Multi", Arrays.asList("  one  two ", "three"))
                                               .putHeader("x-empty", "")
                                               .putHeader("x-blank", "   ")
                                               .putHeader("Content-Type", "application/x-amz-json-1.0")
                                               .build();
        V4CanonicalRequest cr = new V4CanonicalRequest(request, "sha-256", new V4CanonicalRequest.Options(true, true));

        String expected = "POST\n/foo/bar\na=x&a=y&b=2\n"
                          + V4CanonicalRequest.getCanonicalHeadersString(V4CanonicalRequest.getCanonicalHeaders(request))
                          + "\n" + cr.getSignedHeadersString() + "\nsha-256";

        assertEquals(expected, cr.getCanonicalRequestString());
        assertEquals("content-type:application/x-amz-json-1.0\nhost:localhost\nx-blank:\nx-empty:\n"
                     + "x-multi:one two,three\n",
                     V4CanonicalRequest.getCanonicalHeadersString(V4CanonicalRequest.getCanonicalHeaders(request)));
        assertEquals("content-type;host;x-blank;x-empty;x-multi", cr.getSignedHeadersString());
    }

    @Test
    public void canonicalRequest_withEmptyHeaders_shouldSucceed() {
        SdkHttpRequest request = SdkHttpRequest.builder()
                                               .protocol("https")
                                               .host("localhost")
                                               .method(SdkHttpMethod.PUT)
                                               .putHeader("foo", "")
                                               .build();
        V4CanonicalRequest cr = new V4CanonicalRequest(request, "sha-256",
                                                       new V4CanonicalRequest.Options(true,
                                                                                      true));

        assertEquals("PUT\n/\n\nfoo:\n\nfoo\nsha-256", cr.getCanonicalRequestString());
    }

    @Test
    public void canonicalRequest_withWhitespaceHeaders_shouldSucceed() {
        SdkHttpRequest request = SdkHttpRequest.builder()
                                               .protocol("https")
                                               .host("localhost")
                                               .method(SdkHttpMethod.PUT)
                                               .putHeader("foo", " ")
                                               .build();
        V4CanonicalRequest cr = new V4CanonicalRequest(request, "sha-256",
                                                       new V4CanonicalRequest.Options(true,
                                                                                      true));

        assertEquals("PUT\n/\n\nfoo:\n\nfoo\nsha-256", cr.getCanonicalRequestString());
    }

    @Test
    public void canonicalRequest_WithNullParamValue_shouldIncludeEquals() {
        SdkHttpRequest request = SdkHttpRequest.builder()
                                               .protocol("https")
                                               .host("localhost")
                                               .method(SdkHttpMethod.PUT)
                                               .putRawQueryParameter("foo", (String) null)
                                               .build();
        V4CanonicalRequest cr = new V4CanonicalRequest(request, "sha-256",
                                                       new V4CanonicalRequest.Options(true,
                                                                                      true));

        assertEquals("PUT\n/\nfoo=\n\n\nsha-256", cr.getCanonicalRequestString());
    }

    @Test
    public void canonicalRequest_WithEmptyParamKey_shouldExcludeParam() {
        SdkHttpRequest request = SdkHttpRequest.builder()
                                               .protocol("https")
                                               .host("localhost")
                                               .method(SdkHttpMethod.PUT)
                                               .putRawQueryParameter("", "")
                                               .build();
        V4CanonicalRequest cr = new V4CanonicalRequest(request, "sha-256",
                                                       new V4CanonicalRequest.Options(true,
                                                                                      true));

        assertEquals("PUT\n/\n\n\n\nsha-256", cr.getCanonicalRequestString());
    }

    private static class TestCase {
        private final String name;
        private final String path;
        private final String expectedPath;
        private final V4CanonicalRequest canonicalRequest;

        private TestCase(String name,
                         String path,
                         String expectedPath,
                         boolean doubleUrlEncode,
                         boolean normalizePath) {
            SdkHttpRequest request = SdkHttpRequest.builder()
                                                   .protocol("https")
                                                   .host("localhost")
                                                   .encodedPath(path)
                                                   .method(SdkHttpMethod.PUT)
                                                   .build();
            this.name = name;
            this.path = path;
            this.expectedPath = expectedPath;
            this.canonicalRequest = new V4CanonicalRequest(request, "sha-256",
                                                           new V4CanonicalRequest.Options(doubleUrlEncode, normalizePath));
        }

        @Override
        public String toString() {
            return ToString.builder("TestCase")
                           .add("name", name)
                           .add("path", path)
                           .add("expectedPath", expectedPath)
                           .build();
        }
    }
}
