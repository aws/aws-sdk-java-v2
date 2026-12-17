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

package software.amazon.awssdk.enhanced.dynamodb.internal.mapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import software.amazon.awssdk.annotations.SdkInternalApi;

/**
 * Splits a source name with ASCII letters, digits, and a fixed separator set.
 *
 * <p>
 * {@code A} through {@code Z} and {@code a} through {@code z} are letters. {@code 0} through {@code 9} are digits.
 * {@code _}, {@code -}, {@code .}, space, tab, and newline separate words. A character outside that set is copied
 * and does not start a word. Case conversion uses those ASCII ranges on every JDK.
 */
@SdkInternalApi
public final class AsciiAttributeWords {
    private AsciiAttributeWords() {
    }

    /**
     * Returns the lowercase words in the source name.
     *
     * @param sourceName the source name
     * @return the lowercase words, in order
     * @throws IllegalArgumentException when the source name contains no word
     */
    public static List<String> split(String sourceName) {
        List<String> words = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int length = sourceName.length();

        for (int i = 0; i < length; i++) {
            char character = sourceName.charAt(i);
            if (isSeparator(character)) {
                finishWord(words, current);
                continue;
            }
            if (current.length() > 0 && startsNewWord(current.charAt(current.length() - 1), character, sourceName, i)) {
                finishWord(words, current);
            }
            current.append(character);
        }
        finishWord(words, current);

        if (words.isEmpty()) {
            throw new IllegalArgumentException("Built-in attribute naming failed for source name '" + sourceName
                                               + "' because it contains no word. The source name must contain a word.");
        }

        List<String> lowercaseWords = new ArrayList<>(words.size());
        for (String word : words) {
            lowercaseWords.add(toLowerCase(word));
        }
        return Collections.unmodifiableList(lowercaseWords);
    }

    /**
     * Returns the word with ASCII letters uppercased.
     *
     * @param word a word that is already split
     * @return the word with {@code a} through {@code z} uppercased
     */
    public static String toUpperCase(String word) {
        StringBuilder result = new StringBuilder(word.length());
        for (int i = 0; i < word.length(); i++) {
            result.append(toUpper(word.charAt(i)));
        }
        return result.toString();
    }

    /**
     * Returns the word with its first ASCII letter uppercased.
     *
     * @param word a lowercase word
     * @return the word with the first {@code a} through {@code z} uppercased
     */
    public static String capitalize(String word) {
        char first = word.charAt(0);
        if (!isLower(first)) {
            return word;
        }
        return toUpper(first) + word.substring(1);
    }

    private static boolean startsNewWord(char previous, char current, String sourceName, int index) {
        if (isLower(previous) && isUpper(current)) {
            return true;
        }
        if (isDigit(previous) && isUpper(current)) {
            return true;
        }
        return isUpper(previous)
               && isUpper(current)
               && index + 1 < sourceName.length()
               && isLower(sourceName.charAt(index + 1));
    }

    private static boolean isSeparator(char character) {
        return character == '_'
               || character == '-'
               || character == '.'
               || character == ' '
               || character == '\t'
               || character == '\n';
    }

    private static boolean isUpper(char character) {
        return character >= 'A' && character <= 'Z';
    }

    private static boolean isLower(char character) {
        return character >= 'a' && character <= 'z';
    }

    private static boolean isDigit(char character) {
        return character >= '0' && character <= '9';
    }

    private static char toLower(char character) {
        if (isUpper(character)) {
            return (char) (character + ('a' - 'A'));
        }
        return character;
    }

    private static char toUpper(char character) {
        if (isLower(character)) {
            return (char) (character - ('a' - 'A'));
        }
        return character;
    }

    private static String toLowerCase(String word) {
        StringBuilder result = new StringBuilder(word.length());
        for (int i = 0; i < word.length(); i++) {
            result.append(toLower(word.charAt(i)));
        }
        return result.toString();
    }

    private static void finishWord(List<String> words, StringBuilder current) {
        if (current.length() > 0) {
            words.add(current.toString());
            current.setLength(0);
        }
    }
}
