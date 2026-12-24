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

import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.annotations.ThreadSafe;

/**
 * Transforms a source name into the stored attribute name.
 *
 * <p>
 * {@code customerId} is stored as {@code customer_id}.
 * {@snippet :
 *   AttributeNamingStrategy strategy = BuiltInAttributeNamingStrategy.LOWER_SNAKE_CASE;
 *   strategy.transform("customerId");
 * }
 *
 * <p>
 * For a bean or an immutable model, an
 * {@link software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbAttribute} value is stored as written.
 * That value is not passed to {@link #transform(String)}. Each other property name is a source name. With no
 * strategy, that property name is stored.
 *
 * <p>
 * For a static schema, the {@code name(...)} value is the source name.
 *
 * <p>
 * A discovered child uses the same strategy. A schema supplied by the caller keeps the names it already has.
 *
 * <p>
 * {@link #transform(String)} returns the same stored name for the same source name. It may run concurrently.
 *
 * <p>
 * The bean and immutable caches keep one schema for each class and strategy instance. Two instances that compare
 * equal remain two cache entries.
 *
 * <p>
 * Replacing or clearing the strategy does not rename stored items or expression text.
 */
@SdkPublicApi
@ThreadSafe
@FunctionalInterface
public interface AttributeNamingStrategy {

    /**
     * Returns the stored attribute name for the source name.
     *
     * @param sourceName the source name
     * @return the stored attribute name
     */
    String transform(String sourceName);
}
