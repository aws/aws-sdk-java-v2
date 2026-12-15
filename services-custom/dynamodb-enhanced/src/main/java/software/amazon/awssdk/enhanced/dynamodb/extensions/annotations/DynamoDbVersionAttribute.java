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

package software.amazon.awssdk.enhanced.dynamodb.extensions.annotations;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.enhanced.dynamodb.internal.extensions.VersionRecordAttributeTags;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.BeanTableSchemaAttributeTag;

/**
 * Denotes this attribute as recording the version record number to be used for optimistic locking. Every time a record
 * with this attribute is written to the database it will be incremented and a condition added to the request to check
 * for an exact match of the old version.
 * <p>
 * <b>Version Calculation:</b> The first version written to a new record is calculated as {@code startAt + incrementBy}.
 * For example, with {@code startAt=0} and {@code incrementBy=1} (defaults), the first version is 1.
 * To start versioning from 0, use {@code startAt=-1} and {@code incrementBy=1}, which produces first version = 0.
 */
@SdkPublicApi
@Target({ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@BeanTableSchemaAttributeTag(VersionRecordAttributeTags.class)
public @interface DynamoDbVersionAttribute {
    /**
     * The starting value for the version attribute.
     * Default value - {@code 0}.
     *
     * @return the starting value
     */
    long startAt() default 0;

    /**
     * The amount to increment the version by with each update.
     * Default value - {@code 1}.
     *
     * @return the increment value
     */
    long incrementBy() default 1;

    /**
     * Whether to apply optimistic locking when deleting through {@code deleteItem(T)} or transactional
     * {@code addDeleteItem(table, item)}.
     * <p>
     * When {@code true}, {@link software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable#deleteItem(Object)},
     * {@link software.amazon.awssdk.enhanced.dynamodb.DynamoDbAsyncTable#deleteItem(Object)}, and
     * {@link software.amazon.awssdk.enhanced.dynamodb.model.TransactWriteItemsEnhancedRequest.Builder#addDeleteItem(
     * software.amazon.awssdk.enhanced.dynamodb.MappedTableResource, Object)} add a version condition from the item. A null
     * version attribute then fails with {@link IllegalStateException} (synchronously for sync deletes and request builders;
     * through the returned {@link java.util.concurrent.CompletableFuture} for async {@code deleteItem(T)}). If the item is
     * absent or the version does not match, DynamoDB fails with
     * {@link software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException}. Default is {@code false} for
     * backwards compatibility.
     * <p>
     * This flag is not applied by {@code deleteItem(Key)}, batch {@code addDeleteItem}, or transactional
     * {@code addDeleteItem(table, key)}. Those paths stay unconditional unless the caller sets {@code optimisticLocking} on a
     * delete request (batch writes cannot carry a condition).
     * <p>
     * The flag is honored only by SDK versions that include this member. An application compiled against a newer SDK but run
     * with an older jar silently ignores {@code useVersionOnDelete} and deletes without a version check.
     *
     * @return true if version checking should be used on item-based deletes that carry a version attribute
     */
    boolean useVersionOnDelete() default false;

}
