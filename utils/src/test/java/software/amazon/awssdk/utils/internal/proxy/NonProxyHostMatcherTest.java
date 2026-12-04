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

package software.amazon.awssdk.utils.internal.proxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.utils.http.SdkHttpUtils;

public class NonProxyHostMatcherTest {

    private static NonProxyHostMatcher matcher(String... entries) {
        return NonProxyHostMatcher.create(Arrays.asList(entries));
    }

    private static Stream<Arguments> singleEntryCases() {
        return Stream.of(
            // Exact entries
            Arguments.of("foo.com", "foo.com", true),
            Arguments.of("foo.com", "a.foo.com", false),
            Arguments.of("foo.com", "foo.co", false),
            // Case and whitespace
            Arguments.of("Foo.COM", "foo.com", true),
            Arguments.of("*.foo.com", "A.Foo.COM", true),
            Arguments.of("foo.com", "FOO.com", true),
            Arguments.of("  foo.com  ", "foo.com", true),
            // Bare wildcard
            Arguments.of("*", "foo.com", true),
            Arguments.of("*", "", true),
            Arguments.of("**", "x", true),
            // Leading wildcard
            Arguments.of("*.foo.com", "a.foo.com", true),
            Arguments.of("*.foo.com", "a.b.foo.com", true),
            Arguments.of("*.foo.com", "foo.com", false),
            Arguments.of("*.foo.com", "xfoo.com", false),
            // The .*? that SdkHttpUtils writes for * behaves like *
            Arguments.of(".*?.foo.com", "a.foo.com", true),
            Arguments.of(".*?.foo.com", "a.b.foo.com", true),
            Arguments.of(".*?.foo.com", "foo.com", false),
            Arguments.of(".*?.foo.com", "xfoo.com", false),
            // Trailing wildcard
            Arguments.of("192.168.*", "192.168.1.1", true),
            Arguments.of("192.168.*", "192.169.1.1", false),
            // Middle wildcards match in order
            Arguments.of("a*b*c", "abc", true),
            Arguments.of("a*b*c", "axxbyyc", true),
            Arguments.of("a*b*c", "acb", false),
            Arguments.of("a*b*c", "axxbyy", false),
            // Wildcard segments do not overlap
            Arguments.of("a*a", "a", false),
            Arguments.of("a*a", "aa", true),
            Arguments.of("ab*ba", "aba", false),
            Arguments.of("ab*ba", "abba", true),
            Arguments.of("a*b*a", "aba", true),
            Arguments.of("a*ab*a", "aba", false),
            // Regex metacharacters are literal
            Arguments.of("foo.com", "fooxcom", false),
            Arguments.of(".*", "abc", false),
            Arguments.of(".*", ".", true),
            Arguments.of("[a-z]+", "abc", false),
            Arguments.of("[a-z]+", "[a-z]+", true),
            Arguments.of("(foo|bar).com", "foo.com", false),
            // Invalid regex does not throw
            Arguments.of("*.foo(.com", "a.foo(.com", true),
            Arguments.of("[", "foo.com", false)
        );
    }

    @ParameterizedTest(name = "entry \"{0}\", host \"{1}\" matches: {2}")
    @MethodSource("singleEntryCases")
    public void matches_singleEntry_returnsExpected(String entry, String host, boolean expected) {
        assertThat(matcher(entry).matches(host)).isEqualTo(expected);
    }

    @Test
    public void nullAndBlankEntries_areSkipped() {
        Set<String> entries = new HashSet<>(Arrays.asList(null, "", "   ", "foo.com"));
        NonProxyHostMatcher matcher = NonProxyHostMatcher.create(entries);
        assertThat(matcher.matches("foo.com")).isTrue();
        assertThat(matcher.matches("")).isFalse();
        assertThat(matcher.matches("bar.com")).isFalse();
    }

    @Test
    public void nullOrEmptyCollection_matchesNothing() {
        assertThat(NonProxyHostMatcher.create(null).matches("foo.com")).isFalse();
        assertThat(NonProxyHostMatcher.create(Collections.emptySet()).matches("foo.com")).isFalse();
    }

    @Test
    public void nullHost_doesNotMatch() {
        assertThat(matcher("*").matches(null)).isFalse();
    }

    @Test
    public void backtrackingRegexEntry_returnsQuickly() {
        NonProxyHostMatcher matcher = matcher("(.*a){20}$");
        String host = repeat("a", 30) + ".com";
        assertTimeoutPreemptively(Duration.ofSeconds(1), () -> assertThat(matcher.matches(host)).isFalse());
    }

    @Test
    public void manyWildcardSegments_returnQuickly() {
        NonProxyHostMatcher matcher = matcher(repeat("*a", 50) + "*b");
        // Ends in "b" so the prefix and suffix checks pass and the middle segments are searched.
        String missingOneSegment = repeat("a", 49) + repeat("c", 10_000) + "b";
        String matchingHost = repeat("a", 10_000) + "b";
        assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
            assertThat(matcher.matches(missingOneSegment)).isFalse();
            assertThat(matcher.matches(matchingHost)).isTrue();
        });
    }

    @Test
    public void wildcardEntryFromSystemProperty_returnsQuickly() {
        String previous = System.getProperty("http.nonProxyHosts");
        try {
            System.setProperty("http.nonProxyHosts", "*.*.*.internal");
            NonProxyHostMatcher matcher = NonProxyHostMatcher.create(SdkHttpUtils.parseNonProxyHostsProperty());
            String host = repeat("a.", 2000) + "com";
            // Ends in ".internal" so the middle segments are searched, but has only one dot before it.
            String oneLabelShort = repeat("a", 2000) + ".b.internal";
            assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
                assertThat(matcher.matches(host)).isFalse();
                assertThat(matcher.matches(oneLabelShort)).isFalse();
            });
        } finally {
            restoreNonProxyHostsProperty(previous);
        }
    }

    @Test
    public void entriesFromSystemProperty_keepWildcardBehaviour() {
        String previous = System.getProperty("http.nonProxyHosts");
        try {
            System.setProperty("http.nonProxyHosts", "*.foo.com|bar.com");
            NonProxyHostMatcher matcher = NonProxyHostMatcher.create(SdkHttpUtils.parseNonProxyHostsProperty());
            assertThat(matcher.matches("a.foo.com")).isTrue();
            assertThat(matcher.matches("bar.com")).isTrue();
            assertThat(matcher.matches("baz.com")).isFalse();
        } finally {
            restoreNonProxyHostsProperty(previous);
        }
    }

    private static void restoreNonProxyHostsProperty(String previous) {
        if (previous == null) {
            System.clearProperty("http.nonProxyHosts");
        } else {
            System.setProperty("http.nonProxyHosts", previous);
        }
    }

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder(s.length() * n);
        for (int i = 0; i < n; i++) {
            sb.append(s);
        }
        return sb.toString();
    }
}
