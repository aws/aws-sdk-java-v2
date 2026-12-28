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

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class UriPathNormalizerTest {

    private static String jdkNormalize(String path) {
        return URI.create("https://h" + path).normalize().getRawPath();
    }

    private static Stream<Arguments> literalCases() {
        return Stream.of(
            Arguments.of("", ""),
            Arguments.of("/", "/"),
            Arguments.of("/a", "/a"),
            Arguments.of("/a/", "/a/"),
            Arguments.of("//a//b//", "/a/b/"),
            Arguments.of("/./a", "/a"),
            Arguments.of("/a/.", "/a/"),
            Arguments.of("/a/b/..", "/a/"),
            Arguments.of("/a/../b", "/b"),
            Arguments.of("/..", "/.."),
            Arguments.of("/../a", "/../a"),
            Arguments.of("/../../a/..", "/../../"),
            Arguments.of("/a/%2E%2E/b", "/a/%2E%2E/b"),
            Arguments.of("/.../a", "/.../a"),
            Arguments.of("/a/.b/..", "/a/"),
            Arguments.of("/foo/bar/.", "/foo/bar/")
        );
    }

    @ParameterizedTest
    @MethodSource("literalCases")
    void normalizeAbsolutePath_matchesLiteralAndJdk(String path, String expected) {
        assertThat(jdkNormalize(path)).isEqualTo(expected);
        assertThat(UriPathNormalizer.normalizeAbsolutePath(path)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/a", "/a/b/c", "/a/b/", "/.a/..b/...", "/a%2F..%2Fb", "/a.b/c..d"})
    void normalizeAbsolutePath_alreadyNormal_returnsSameInstance(String path) {
        assertThat(UriPathNormalizer.normalizeAbsolutePath(path)).isSameAs(path);
    }

    @Test
    void normalizeAbsolutePath_randomPaths_matchJdkNormalize() {
        Random random = new Random(1234);
        String[] tokens = {"a", "b", ".", "..", "", "%2E", ".a", "...", "/"};
        for (int i = 0; i < 100_000; i++) {
            StringBuilder sb = new StringBuilder("/");
            int length = random.nextInt(8);
            for (int j = 0; j < length; j++) {
                sb.append(tokens[random.nextInt(tokens.length)]);
                if (random.nextBoolean()) {
                    sb.append('/');
                }
            }
            String path = sb.toString();
            assertThat(UriPathNormalizer.normalizeAbsolutePath(path)).as(path).isEqualTo(jdkNormalize(path));
        }
    }
}
