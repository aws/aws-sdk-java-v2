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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.utils.StringUtils;

/**
 * Matches request host names against non-proxy host entries without using regular expressions.
 * <p>
 * Every character of an entry is literal except {@code *}, which matches any run of characters (including none). Entries
 * are trimmed and lowercased, and hosts are lowercased before matching, so matching ignores case. The {@code .*?} sequence
 * that {@code SdkHttpUtils} writes in place of {@code *} for entries read from the {@code http.nonProxyHosts} system
 * property or the {@code NO_PROXY} environment variable is turned back into {@code *}. Matching never backtracks. Its worst
 * case is proportional to the host length times the entry length.
 */
@SdkInternalApi
public final class NonProxyHostMatcher {

    private static final String WILDCARD = "*";
    private static final String REWRITTEN_WILDCARD = ".*?";

    private final List<Entry> entries;

    private NonProxyHostMatcher(List<Entry> entries) {
        this.entries = entries;
    }

    public static NonProxyHostMatcher create(Collection<String> nonProxyHosts) {
        if (nonProxyHosts == null) {
            return new NonProxyHostMatcher(Collections.emptyList());
        }
        List<Entry> entries = new ArrayList<>();
        for (String host : nonProxyHosts) {
            if (StringUtils.isBlank(host)) {
                continue;
            }
            entries.add(Entry.create(host));
        }
        return new NonProxyHostMatcher(Collections.unmodifiableList(entries));
    }

    /**
     * Returns true if the given host name matches any entry, ignoring case. Returns false for a null host.
     */
    public boolean matches(String host) {
        if (host == null) {
            return false;
        }
        String lowercaseHost = StringUtils.lowerCase(host);
        for (Entry entry : entries) {
            if (entry.matches(lowercaseHost)) {
                return true;
            }
        }
        return false;
    }

    private static final class Entry {
        private final String exact;
        private final String[] segments;
        private final int literalLength;

        private Entry(String exact, String[] segments, int literalLength) {
            this.exact = exact;
            this.segments = segments;
            this.literalLength = literalLength;
        }

        static Entry create(String rawEntry) {
            String token = StringUtils.lowerCase(rawEntry.trim());
            token = StringUtils.replace(token, REWRITTEN_WILDCARD, WILDCARD);
            if (!token.contains(WILDCARD)) {
                return new Entry(token, null, token.length());
            }
            token = collapseWildcards(token);
            String[] segments = token.split("\\*", -1);
            int literalLength = 0;
            for (String segment : segments) {
                literalLength += segment.length();
            }
            return new Entry(null, segments, literalLength);
        }

        private static String collapseWildcards(String token) {
            StringBuilder sb = new StringBuilder(token.length());
            char previous = 0;
            for (int i = 0; i < token.length(); i++) {
                char c = token.charAt(i);
                if (c != '*' || previous != '*') {
                    sb.append(c);
                }
                previous = c;
            }
            return sb.toString();
        }

        boolean matches(String host) {
            if (exact != null) {
                return host.equals(exact);
            }
            if (literalLength > host.length()) {
                return false;
            }
            String first = segments[0];
            String last = segments[segments.length - 1];
            if (!host.startsWith(first) || !host.endsWith(last)) {
                return false;
            }
            int end = host.length() - last.length();
            int pos = first.length();
            if (end < pos) {
                return false;
            }
            for (int i = 1; i < segments.length - 1; i++) {
                String segment = segments[i];
                int index = host.indexOf(segment, pos);
                if (index < 0 || index + segment.length() > end) {
                    return false;
                }
                pos = index + segment.length();
            }
            return true;
        }
    }
}
