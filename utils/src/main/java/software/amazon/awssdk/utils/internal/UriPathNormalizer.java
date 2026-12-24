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

package software.amazon.awssdk.utils.internal;

import software.amazon.awssdk.annotations.SdkInternalApi;

/**
 * Linear-time path normalization that produces the same result as {@code java.net.URI#normalize()} followed by
 * {@code getRawPath()}, for the raw path of a URI that has an authority.
 */
@SdkInternalApi
public final class UriPathNormalizer {

    private UriPathNormalizer() {
    }

    /**
     * Normalize an absolute raw URI path the way {@code java.net.URI#normalize()} does. Percent-encoded dots
     * (such as {@code %2E}) are treated as ordinary characters.
     *
     * @param rawPath The raw (still percent-encoded) path of a URI with an authority.
     * @return The normalized path. If {@code rawPath} is null, does not start with {@code /}, or is already normal,
     * it is returned unchanged.
     */
    public static String normalizeAbsolutePath(String rawPath) {
        if (rawPath == null || !rawPath.startsWith("/") || !needsNormalization(rawPath)) {
            return rawPath;
        }
        StringBuilder result = new StringBuilder(rawPath.length()).append('/');
        int removableSegments = 0;
        int start = 1;
        while (start < rawPath.length()) {
            int end = segmentEnd(rawPath, start);
            boolean dotDot = isDotDot(rawPath, start, end);
            if (dotDot && removableSegments > 0) {
                result.setLength(result.lastIndexOf("/", result.length() - 2) + 1);
                removableSegments--;
            } else if (end > start && !isDot(rawPath, start, end)) {
                result.append(rawPath, start, end);
                if (end < rawPath.length()) {
                    result.append('/');
                }
                if (!dotDot) {
                    removableSegments++;
                }
            }
            start = end + 1;
        }
        return result.toString();
    }

    private static boolean needsNormalization(String path) {
        int start = 1;
        while (start < path.length()) {
            int end = segmentEnd(path, start);
            if (end == start || isDot(path, start, end) || isDotDot(path, start, end)) {
                return true;
            }
            start = end + 1;
        }
        return false;
    }

    private static int segmentEnd(String path, int start) {
        int slash = path.indexOf('/', start);
        return slash < 0 ? path.length() : slash;
    }

    private static boolean isDot(String path, int start, int end) {
        return end - start == 1 && path.charAt(start) == '.';
    }

    private static boolean isDotDot(String path, int start, int end) {
        return end - start == 2 && path.charAt(start) == '.' && path.charAt(start + 1) == '.';
    }
}
