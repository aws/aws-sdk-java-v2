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

package software.amazon.awssdk.enhanced.dynamodb.internal.update;

import static software.amazon.awssdk.enhanced.dynamodb.internal.EnhancedClientUtils.isNullAttributeValue;
import static software.amazon.awssdk.enhanced.dynamodb.internal.EnhancedClientUtils.keyRef;
import static software.amazon.awssdk.enhanced.dynamodb.internal.EnhancedClientUtils.valueRef;
import static software.amazon.awssdk.enhanced.dynamodb.internal.operations.UpdateItemOperation.NESTED_OBJECT_UPDATE;
import static software.amazon.awssdk.utils.CollectionUtils.filterMap;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.enhanced.dynamodb.TableMetadata;
import software.amazon.awssdk.enhanced.dynamodb.internal.EnhancedClientUtils;
import software.amazon.awssdk.enhanced.dynamodb.internal.mapper.UpdateBehaviorTag;
import software.amazon.awssdk.enhanced.dynamodb.mapper.UpdateBehavior;
import software.amazon.awssdk.enhanced.dynamodb.update.RemoveAction;
import software.amazon.awssdk.enhanced.dynamodb.update.SetAction;
import software.amazon.awssdk.enhanced.dynamodb.update.UpdateExpression;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.utils.Validate;

@SdkInternalApi
public final class UpdateExpressionUtils {

    private static final Pattern PATTERN = Pattern.compile(NESTED_OBJECT_UPDATE);

    /**
     * Expression attribute name placeholders are {@code #} followed by one or more word characters. Matching whole tokens
     * avoids prefix collisions such as {@code #attr} vs {@code #attribute}.
     */
    private static final Pattern EXPRESSION_NAME_TOKEN = Pattern.compile("#[\\w]+");

    private UpdateExpressionUtils() {
    }

    /**
     * A function to specify an initial value if the attribute represented by 'key' does not exist.
     */
    public static String ifNotExists(String key, String initValue) {
        return "if_not_exists(" + keyRef(key) + ", " + valueRef(initValue) + ")";
    }

    /**
     * Creates an {@link UpdateExpression} with SET for non-null attributes and REMOVE for null attributes, except names in
     * {@code nonRemoveAttributes}.
     */
    public static UpdateExpression operationExpression(Map<String, AttributeValue> itemMap,
                                                       TableMetadata tableMetadata,
                                                       List<String> nonRemoveAttributes) {
        return UpdateExpression.mergeExpressions(generateItemSetExpression(itemMap, tableMetadata),
                                                 generateItemRemoveExpression(itemMap, nonRemoveAttributes));
    }

    /**
     * SET actions for every {@code itemMap} entry that is not DynamoDB NULL. For each attribute, {@link UpdateBehavior} is
     * resolved from {@code tableMetadata}.
     */
    static UpdateExpression generateItemSetExpression(Map<String, AttributeValue> itemMap,
                                                      TableMetadata tableMetadata) {
        Map<String, AttributeValue> setAttributes = filterMap(itemMap, e -> !isNullAttributeValue(e.getValue()));
        return UpdateExpression.builder()
                               .actions(setActionsFor(setAttributes, tableMetadata))
                               .build();
    }

    /**
     * REMOVE actions for NULL-valued {@code itemMap} attributes, except names in {@code nonRemoveAttributes} (e.g. already
     * updated elsewhere when merging expressions).
     */
    static UpdateExpression generateItemRemoveExpression(Map<String, AttributeValue> itemMap,
                                                         Collection<String> nonRemoveAttributes) {
        Map<String, AttributeValue> removeAttributes = filterMap(itemMap, e -> isNullAttributeValue(e.getValue())
                                                                               && !nonRemoveAttributes.contains(e.getKey()));
        return UpdateExpression.builder()
                               .actions(removeActionsFor(removeAttributes))
                               .build();
    }

    /**
     * Creates a list of SET actions for all attributes supplied in the map.
     */
    static List<SetAction> setActionsFor(Map<String, AttributeValue> attributesToSet, TableMetadata tableMetadata) {
        return attributesToSet.entrySet()
                              .stream()
                              .map(entry -> setValue(entry.getKey(),
                                                     entry.getValue(),
                                                     UpdateBehaviorTag.resolveForAttribute(entry.getKey(), tableMetadata)))
                              .collect(Collectors.toList());
    }

    /**
     * Creates a list of REMOVE actions for all attributes supplied in the map.
     */
    static List<RemoveAction> removeActionsFor(Map<String, AttributeValue> attributesToSet) {
        return attributesToSet.entrySet()
                              .stream()
                              .map(entry -> remove(entry.getKey()))
                              .collect(Collectors.toList());
    }

    /**
     * Distinct top-level names from non-null expressions (see {@link UpdateExpressionConverter#findAttributeNames}). Skips
     * {@code null} elements; used to avoid REMOVE when those attributes are updated in other expressions.
     */
    static Set<String> attributesPresentInOtherExpressions(Collection<UpdateExpression> updateExpressions) {
        return updateExpressions.stream()
                                .filter(Objects::nonNull)
                                .map(UpdateExpressionConverter::findAttributeNames)
                                .flatMap(List::stream)
                                .collect(Collectors.toSet());
    }

    /**
     * Resolves an update path by substituting whole expression attribute name placeholders (e.g. {@code #a} -> logical name).
     * Only complete {@code #[\\w]+} tokens are replaced, so a shorter placeholder such as {@code #attr} cannot corrupt a longer
     * one such as {@code #attribute}. Prefer {@link #resolvePathSegments(String, Map)} for overlap detection.
     */
    static String resolveDocumentPath(String fullAttributePath, Map<String, String> expressionNames) {
        if (fullAttributePath == null) {
            return null;
        }
        Map<String, String> names = expressionNames == null ? Collections.emptyMap() : expressionNames;
        if (names.isEmpty()) {
            return fullAttributePath;
        }

        Matcher matcher = EXPRESSION_NAME_TOKEN.matcher(fullAttributePath);
        StringBuffer resolved = new StringBuffer();
        while (matcher.find()) {
            String token = matcher.group();
            String replacement = names.getOrDefault(token, token);
            matcher.appendReplacement(resolved, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(resolved);
        return resolved.toString();
    }

    /**
     * Tokenizes {@code path} and resolves each expression-name placeholder to one path segment.
     * <p>
     * A {@code #token} mapping is always a single {@link DocumentPathSegment#mapKey(String) map-key} segment, even when the
     * mapped attribute name contains {@code '.'}. Bare {@code '.'} and {@code [n]} in the path syntax create additional
     * segments (nested map access and list indexes).
     *
     * @param path the update action path, possibly containing {@code #} placeholders, {@code .}, and {@code [n]}
     * @param expressionNames placeholder-to-attribute-name map for this action, or {@code null}
     * @return resolved path segments; never {@code null}
     * @throws IllegalArgumentException if {@code path} is null/blank or malformed
     */
    static List<DocumentPathSegment> resolvePathSegments(String path, Map<String, String> expressionNames) {
        Validate.paramNotNull(path, "path");
        Validate.isTrue(!path.isEmpty(), "Update expression path must not be empty");

        Map<String, String> names = expressionNames == null ? Collections.emptyMap() : expressionNames;
        List<DocumentPathSegment> segments = new ArrayList<>();
        int i = 0;
        int length = path.length();

        while (i < length) {
            char c = path.charAt(i);
            if (c == '.') {
                throw new IllegalArgumentException("Malformed update expression path '" + path + "': unexpected '.'");
            }
            if (c == '#') {
                Matcher matcher = EXPRESSION_NAME_TOKEN.matcher(path);
                if (!matcher.find(i) || matcher.start() != i) {
                    throw new IllegalArgumentException("Malformed update expression path '" + path
                                                       + "': invalid expression attribute name token");
                }
                String token = matcher.group();
                segments.add(DocumentPathSegment.mapKey(names.getOrDefault(token, token)));
                i = matcher.end();
            } else if (c == '[') {
                int closing = path.indexOf(']', i);
                if (closing < 0) {
                    throw new IllegalArgumentException("Malformed update expression path '" + path
                                                       + "': unclosed list index");
                }
                String indexText = path.substring(i + 1, closing);
                if (indexText.isEmpty() || !indexText.chars().allMatch(Character::isDigit)) {
                    throw new IllegalArgumentException("Malformed update expression path '" + path
                                                       + "': invalid list index");
                }
                segments.add(DocumentPathSegment.listIndex(Integer.parseInt(indexText)));
                i = closing + 1;
            } else {
                int start = i;
                while (i < length) {
                    char ch = path.charAt(i);
                    if (ch == '.' || ch == '[') {
                        break;
                    }
                    if (ch == '#') {
                        throw new IllegalArgumentException("Malformed update expression path '" + path
                                                           + "': '#' must start an expression attribute name token");
                    }
                    i++;
                }
                String literal = path.substring(start, i);
                if (literal.isEmpty()) {
                    throw new IllegalArgumentException("Malformed update expression path '" + path
                                                       + "': empty path segment");
                }
                segments.add(DocumentPathSegment.mapKey(literal));
            }

            if (i < length && path.charAt(i) == '.') {
                i++;
                if (i >= length) {
                    throw new IllegalArgumentException("Malformed update expression path '" + path
                                                       + "': trailing '.'");
                }
            }
        }

        return Collections.unmodifiableList(segments);
    }

    /**
     * Returns whether two resolved document paths overlap in the DynamoDB sense: equal paths, or one is a proper prefix of
     * the other (parent/child). Sibling map keys and different list indexes do not overlap.
     */
    static boolean documentPathsOverlap(List<DocumentPathSegment> left, List<DocumentPathSegment> right) {
        Validate.paramNotNull(left, "left");
        Validate.paramNotNull(right, "right");
        if (left.isEmpty() || right.isEmpty()) {
            return false;
        }
        if (left.equals(right)) {
            return true;
        }
        List<DocumentPathSegment> shorter = left.size() <= right.size() ? left : right;
        List<DocumentPathSegment> longer = left.size() <= right.size() ? right : left;
        return longer.subList(0, shorter.size()).equals(shorter);
    }

    /**
     * Creates a REMOVE action for an attribute, using a token as a placeholder for the attribute name.
     */
    private static RemoveAction remove(String attributeName) {
        return RemoveAction.builder()
                           .path(keyRef(attributeName))
                           .expressionNames(Collections.singletonMap(keyRef(attributeName), attributeName))
                           .build();
    }

    /**
     * Creates a SET action for an attribute, using a token as a placeholder for the attribute name.
     *
     * @see UpdateBehavior for information about the values available.
     */
    private static SetAction setValue(String attributeName, AttributeValue value, UpdateBehavior updateBehavior) {
        return SetAction.builder()
                        .path(keyRef(attributeName))
                        .value(behaviorBasedValue(updateBehavior).apply(attributeName))
                        .expressionNames(expressionNamesFor(attributeName))
                        .expressionValues(Collections.singletonMap(valueRef(attributeName), value))
                        .build();
    }

    /**
     * When we know we want to update the attribute no matter if it exists or not, we simply need to replace the value with
     * a value token in the expression. If we only want to set the value if the attribute doesn't exist, we use
     * the DDB function ifNotExists.
     */
    private static Function<String, String> behaviorBasedValue(UpdateBehavior updateBehavior) {
        switch (updateBehavior) {
            case WRITE_ALWAYS:
                return v -> valueRef(v);
            case WRITE_IF_NOT_EXISTS:
                return k -> ifNotExists(k, k);
            default:
                throw new IllegalArgumentException("Unsupported update behavior '" + updateBehavior + "'");
        }
    }

    /**
     * Simple utility method that can create an ExpressionNames map based on a list of attribute names.
     */
    private static Map<String, String> expressionNamesFor(String attributeNames) {
        if (attributeNames.contains(NESTED_OBJECT_UPDATE)) {
            return Arrays.stream(PATTERN.split(attributeNames)).distinct()
                         .collect(Collectors.toMap(EnhancedClientUtils::keyRef, Function.identity()));
        }

        return Collections.singletonMap(keyRef(attributeNames), attributeNames);
    }
}
