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

package software.amazon.awssdk.enhanced.dynamodb.mapper;

import java.util.List;
import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.enhanced.dynamodb.internal.mapper.AsciiAttributeWords;

/**
 * Splits a source name into lowercase words using the built-in boundaries.
 *
 * <p>
 * A lowercase ASCII letter or a digit followed by an uppercase ASCII letter starts a word. Two uppercase ASCII
 * letters followed by a lowercase ASCII letter start a word before the second uppercase letter. Digits stay with
 * the preceding word unless a separator divides them. Underscore, hyphen, and dot end the current word and are not
 * copied. Every other character is copied and does not start a word.
 *
 * <p>
 * The four case classes call {@link #split(String)}. A custom strategy may call it, or skip it and define its own.
 *
 * <p>
 * A null source throws {@link NullPointerException}. An empty name throws {@link IllegalArgumentException}.
 * A source made only of those separators, such as {@code "___"}, fails. A space is a word.
 */
@SdkPublicApi
@ThreadSafe
public final class AttributeNamingWordSplitter {
    private AttributeNamingWordSplitter() {
    }

    /**
     * Returns the lowercase words in the source name.
     *
     * @param sourceName the Java property name, or the static {@code name(...)} value
     * @return the lowercase words, in order
     * @throws NullPointerException when the source name is null
     * @throws IllegalArgumentException when the source name contains no word
     */
    public static List<String> split(String sourceName) {
        return AsciiAttributeWords.split(sourceName);
    }
}
