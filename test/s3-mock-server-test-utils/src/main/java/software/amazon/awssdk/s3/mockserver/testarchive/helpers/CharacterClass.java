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

package software.amazon.awssdk.s3.mockserver.testarchive.helpers;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import software.amazon.awssdk.s3.mockserver.testarchive.Dimension;

public final class CharacterClass {

    private static final CharacterClass LONE_SURROGATE = of("lone-surrogate", "a\uD800b");

    private final String label;
    private final String value;

    private CharacterClass(String label, String value) {
        this.label = label;
        this.value = value;
    }

    public static List<CharacterClass> printableAsciiHeaderValues() {
        return Collections.unmodifiableList(Arrays.asList(
                of("plain", "inline"),
                of("quoted-filename", "attachment; filename=\"a b.txt\""),
                of("separators", "a=b&c;d,e"),
                of("percent-plus", "100% + 1"),
                of("literal-escapes", "a%20b%2Fc"),
                of("question-hash", "a?b#c"),
                of("tilde-star-slash", "a~b*c/d"),
                of("quotes-angles-backslash", "'a' <b> \\c"),
                of("inner-double-space", "a  b"),
                of("rfc5987-filename", "attachment; filename*=UTF-8''caf%C3%A9.txt"),
                of("rfc2047-word", "=?UTF-8?B?Y2Fmw6k=?=")));
    }

    public static List<CharacterClass> otherHeaderValues() {
        return Collections.unmodifiableList(Arrays.asList(
                of("edge-spaces", " a "),
                of("tab", "a\tb"),
                of("cr", "a\rb"),
                of("lf", "a\nb"),
                of("c0-u0001", "a\u0001b"),
                of("del", "a\u007Fb"),
                of("latin1", "caf" + chars(0xE9)),
                of("nbsp", "a\u00A0b"),
                of("cjk", chars(0x65E5, 0x672C)),
                of("emoji", "e-" + chars(0x1F600)),
                of("nfd", "cafe" + chars(0x301))));
    }

    public static CharacterClass loneSurrogate() {
        return LONE_SURROGATE;
    }

    public static List<CharacterClass> objectKeys() {
        return Collections.unmodifiableList(Arrays.asList(
                of("space", "a b"),
                of("edge-spaces", " a "),
                of("plus", "a+b"),
                of("percent", "100%"),
                of("literal-escapes", "a%20b%2Fc"),
                of("question-hash", "a?b#c"),
                of("separators", "a=b&c;d,e"),
                of("tilde-star", "a~b*c"),
                of("xml-specials", "a&b<c>d\"e'f"),
                of("backslash", "a\\b"),
                of("operation-words", "uploads-partNumber-uploadId"),
                of("double-slash", "a//b"),
                of("trailing-slash", "a/"),
                of("dot-segment", "a/./b"),
                of("inner-dot-dot", "a/../b"),
                of("tab", "a\tb"),
                of("cr", "a\rb"),
                of("lf", "a\nb"),
                of("crlf", "a\r\nb"),
                of("c0-u0001", "a\u0001b"),
                of("del", "a\u007Fb"),
                of("latin1", "caf" + chars(0xE9)),
                of("nbsp", "a\u00A0b"),
                of("nel", "a\u0085b"),
                of("cjk", chars(0x65E5, 0x672C)),
                of("emoji", "e-" + chars(0x1F600)),
                of("nfd", "cafe" + chars(0x301)),
                of("u2028", "a" + chars(0x2028) + "b"),
                of("ufffd", "a" + chars(0xFFFD) + "b"),
                of("ufffe", "a" + chars(0xFFFE) + "b")));
    }

    public static List<CharacterClass> refusedObjectKeys() {
        return Collections.unmodifiableList(Arrays.asList(
                of("nul", "a\u0000b"),
                of("leading-dot-dot", "../a"),
                of("only-dot-dot", "..")));
    }

    public static CharacterClass of(String label, String value) {
        if (label == null || label.isEmpty() || label.contains(", ") || label.contains("=")) {
            throw new IllegalArgumentException("a character class needs a label usable in a row name: " + label);
        }
        if (value == null) {
            throw new IllegalArgumentException("character class " + label + " has no value");
        }
        return new CharacterClass(label, value);
    }

    public static Dimension<CharacterClass> dimension(String dimensionLabel, List<CharacterClass> classes) {
        Set<String> labels = new HashSet<>();
        for (CharacterClass c : classes) {
            if (!labels.add(c.label())) {
                throw new IllegalArgumentException("character class " + c.label() + " is listed twice");
            }
        }
        return Dimension.of(dimensionLabel, CharacterClass::label, classes);
    }

    public static String escaped(String value) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                sb.append(String.format("\\u%04X", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    public String label() {
        return label;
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
        CharacterClass that = (CharacterClass) o;
        return label.equals(that.label) && value.equals(that.value);
    }

    @Override
    public int hashCode() {
        return 31 * label.hashCode() + value.hashCode();
    }

    @Override
    public String toString() {
        return "CharacterClass[label=" + label + ", value=" + escaped(value) + "]";
    }

    private static String chars(int... codePoints) {
        return new String(codePoints, 0, codePoints.length);
    }
}
