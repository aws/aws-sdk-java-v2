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

import static software.amazon.awssdk.enhanced.dynamodb.internal.EnhancedClientUtils.getNestedSchema;
import static software.amazon.awssdk.enhanced.dynamodb.internal.EnhancedClientUtils.isNullAttributeValue;
import static software.amazon.awssdk.enhanced.dynamodb.internal.EnhancedClientUtils.keyRef;
import static software.amazon.awssdk.enhanced.dynamodb.internal.EnhancedClientUtils.valueRef;
import static software.amazon.awssdk.enhanced.dynamodb.internal.operations.UpdateItemOperation.NESTED_OBJECT_UPDATE;
import static software.amazon.awssdk.utils.CollectionUtils.filterMap;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.internal.EnhancedClientUtils;
import software.amazon.awssdk.enhanced.dynamodb.internal.mapper.UpdateBehaviorTag;
import software.amazon.awssdk.enhanced.dynamodb.mapper.UpdateBehavior;
import software.amazon.awssdk.enhanced.dynamodb.update.RemoveAction;
import software.amazon.awssdk.enhanced.dynamodb.update.SetAction;
import software.amazon.awssdk.enhanced.dynamodb.update.UpdateExpression;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

@SdkInternalApi
public final class UpdateExpressionUtils {

    private static final Pattern PATTERN = Pattern.compile(NESTED_OBJECT_UPDATE);

    private UpdateExpressionUtils() {
    }

    /**
     * A function to specify an initial value if the attribute represented by 'key' does not exist.
     */
    public static String ifNotExists(String key, String initValue) {
        return "if_not_exists(" + keyRef(key) + ", " + valueRef(initValue) + ")";
    }

    /**
     * Generates an UpdateExpression representing a POJO, with only SET and REMOVE actions.
     */
    public static UpdateExpression operationExpression(Map<String, AttributeValue> itemMap,
                                                       TableSchema<?> tableSchema,
                                                       List<String> nonRemoveAttributes) {

        Map<String, AttributeValue> setAttributes = filterMap(itemMap, e -> !isNullAttributeValue(e.getValue()));
        UpdateExpression setAttributeExpression = UpdateExpression.builder()
                                                                  .actions(setActionsFor(setAttributes, tableSchema))
                                                                  .build();

        Map<String, AttributeValue> removeAttributes =
            filterMap(itemMap, e -> isNullAttributeValue(e.getValue()) && !nonRemoveAttributes.contains(e.getKey()));

        UpdateExpression removeAttributeExpression = UpdateExpression.builder()
                                                                     .actions(removeActionsFor(removeAttributes))
                                                                     .build();

        return UpdateExpression.mergeExpressions(setAttributeExpression, removeAttributeExpression);
    }

    /**
     * Creates a list of SET actions for all attributes supplied in the map.
     */
    private static List<SetAction> setActionsFor(Map<String, AttributeValue> attributesToSet, TableSchema<?> tableSchema) {
        List<SetAction> actions = new ArrayList<>();
        for (Map.Entry<String, AttributeValue> entry : attributesToSet.entrySet()) {
            String key = entry.getKey();
            AttributeValue value = entry.getValue();

            if (key.contains(NESTED_OBJECT_UPDATE)) {
                TableSchema<?> currentSchema = tableSchema;
                // Keep trailing empty segments so keys ending with the marker are rejected instead of
                // silently resolving the parent segment as the leaf attribute name.
                List<String> pathFieldNames = Arrays.asList(PATTERN.split(key, -1));
                validateNestedPathSegments(pathFieldNames, key);
                String attributeName = pathFieldNames.get(pathFieldNames.size() - 1);
                // For a path like childrenByName.entry.name, the map entry has no child schema.
                // A name tag in the parent schema belongs to another field, so use WRITE_ALWAYS.
                boolean schemaResolved = true;

                for (int i = 0; i < pathFieldNames.size() - 1; i++) {
                    Optional<? extends TableSchema<?>> nestedSchema = getNestedSchema(currentSchema, pathFieldNames.get(i));
                    if (!nestedSchema.isPresent()) {
                        schemaResolved = false;
                        break;
                    }
                    currentSchema = nestedSchema.get();
                }

                actions.add(setValue(key, value,
                                     schemaResolved
                                     ? UpdateBehaviorTag.resolveForAttribute(attributeName, currentSchema.tableMetadata())
                                     : UpdateBehavior.WRITE_ALWAYS));
            } else {
                actions.add(setValue(key, value, UpdateBehaviorTag.resolveForAttribute(key, tableSchema.tableMetadata())));
            }
        }
        return actions;
    }

    private static void validateNestedPathSegments(List<String> pathFieldNames, String key) {
        if (pathFieldNames.size() < 2) {
            throw new IllegalArgumentException(
                String.format("Nested attribute key '%s' is malformed and is not allowed.", key));
        }
        for (String segment : pathFieldNames) {
            if (segment == null || segment.isEmpty()) {
                throw new IllegalArgumentException(
                    String.format("Nested attribute key '%s' contains an empty path segment and is not allowed.", key));
            }
        }
    }

    /**
     * Creates a list of REMOVE actions for all attributes supplied in the map.
     */
    private static List<RemoveAction> removeActionsFor(Map<String, AttributeValue> attributesToSet) {
        return attributesToSet.entrySet()
                              .stream()
                              .map(entry -> remove(entry.getKey()))
                              .collect(Collectors.toList());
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