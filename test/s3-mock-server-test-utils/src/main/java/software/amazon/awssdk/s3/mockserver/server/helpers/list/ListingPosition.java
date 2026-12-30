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

package software.amazon.awssdk.s3.mockserver.server.helpers.list;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Comparator;
import software.amazon.awssdk.s3.mockserver.helpers.ByteArrays;

public final class ListingPosition {

    public static final Comparator<String> UTF8_ORDER = (a, b) -> {
        byte[] x = a.getBytes(StandardCharsets.UTF_8);
        byte[] y = b.getBytes(StandardCharsets.UTF_8);
        return ByteArrays.compareUnsigned(x, y);
    };

    private static final String TOKEN_TAG = "mockserver-mock-list:";

    private ListingPosition() {
    }

    public static String continuationAfter(String position) {
        return Base64.getEncoder().encodeToString((TOKEN_TAG + position).getBytes(StandardCharsets.UTF_8));
    }

    public static String resumeAfter(String token) {
        String decoded;
        try {
            decoded = new String(Base64.getDecoder().decode(token), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            decoded = "";
        }
        if (!decoded.startsWith(TOKEN_TAG)) {
            throw new IllegalArgumentException("continuation-token " + token + " was not minted by "
                    + "this mock; only S3 can resume from its own tokens");
        }
        return decoded.substring(TOKEN_TAG.length());
    }
}
