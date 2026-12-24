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

package software.amazon.awssdk.s3.mockserver.server;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

public final class HeaderOctets {

    private static final char HTAB = '\t';
    private static final char DEL = 0x7F;
    private static final char LAST_OCTET = 0xFF;

    private HeaderOctets() {
    }

    public static String utf8(String text) {
        return new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
    }

    public static byte[] toBytes(String octets) {
        for (int i = 0; i < octets.length(); i++) {
            if (octets.charAt(i) > LAST_OCTET) {
                throw new IllegalArgumentException("not an octet string: " + escaped(octets) + " holds U+"
                        + String.format("%04X", (int) octets.charAt(i)));
            }
        }
        return octets.getBytes(StandardCharsets.ISO_8859_1);
    }

    public static String decodeUtf8(String octets) {
        byte[] bytes = toBytes(octets);
        String text = new String(bytes, StandardCharsets.UTF_8);
        return java.util.Arrays.equals(text.getBytes(StandardCharsets.UTF_8), bytes) ? text : null;
    }

    public static boolean isDeliverable(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c < 0x20 && c != HTAB) || c == DEL || c > LAST_OCTET) {
                return false;
            }
        }
        return true;
    }

    public static void checkResponseHead(Response response) {
        for (Map.Entry<String, List<String>> header : response.headers().entrySet()) {
            if (!isToken(header.getKey())) {
                throw new IllegalArgumentException("response header name " + escaped(header.getKey())
                        + " is not an RFC 9110 token, which both transports deliver alike");
            }
            for (String value : header.getValue()) {
                if (value == null) {
                    throw new IllegalArgumentException("response header " + header.getKey() + " has no value");
                }
                if (!isDeliverable(value)) {
                    throw new IllegalArgumentException("response header " + header.getKey() + ": " + escaped(value)
                            + " is not an octet string both transports deliver alike (HTAB, U+0020-U+007E,"
                            + " U+0080-U+00FF); write UTF-8 with HeaderOctets.utf8");
                }
            }
        }
    }

    static boolean isToken(String name) {
        if (name.isEmpty()) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean alnum = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
            if (!alnum && "!#$%&'*+-.^_`|~".indexOf(c) < 0) {
                return false;
            }
        }
        return true;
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
}
