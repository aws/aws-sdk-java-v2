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

import java.nio.charset.StandardCharsets;
import java.util.List;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.utils.http.SdkHttpUtils;

public final class ObjectKeys {

    private ObjectKeys() {
    }

    public static String requestKey(CapturedRequest request) {
        String path = request.path();
        String raw = path.startsWith("/") ? path.substring(1) : path;
        return SdkHttpUtils.urlDecode(raw.replace("+", "%2B"));
    }

    public static String copySource(CapturedRequest request) {
        List<String> values = request.headers().get("x-amz-copy-source");
        if (values == null || values.size() != 1) {
            throw new IllegalArgumentException("expected one x-amz-copy-source on " + request.method() + " "
                    + request.path() + ", found " + values);
        }
        String raw = values.get(0);
        int q = raw.indexOf('?');
        String unversioned = q < 0 ? raw : raw.substring(0, q);
        return SdkHttpUtils.urlDecode(unversioned.replace("+", "%2B"));
    }

    public static String encodedPath(String key, boolean secondSlashEncoded) {
        StringBuilder out = new StringBuilder("/");
        for (byte b : key.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xFF;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '.' || c == '_' || c == '~' || c == '/') {
                out.append((char) c);
            } else {
                out.append('%').append(String.format("%02X", c));
            }
        }
        String path = out.toString();
        if (!secondSlashEncoded) {
            return path;
        }
        return path.replace("//", "/%2F");
    }
}
