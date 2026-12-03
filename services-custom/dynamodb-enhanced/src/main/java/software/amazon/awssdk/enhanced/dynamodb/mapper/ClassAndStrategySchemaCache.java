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

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.ThreadSafe;

/**
 * Caches a finished table schema by class and strategy identity.
 * <p>
 * The class is a weak key. A null strategy keeps the schema built without a strategy.
 * A strategy matches by {@code ==}. The cache holds that strategy weakly.
 * A custom strategy can be collected after the caller drops it.
 * <p>
 * This cache is thread-safe. Two builders of the same key keep the first published schema.
 */
@SdkInternalApi
@ThreadSafe
final class ClassAndStrategySchemaCache<S> {
    private final Map<Class<?>, Bindings<S>> schemas =
        Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * Returns the schema for the class and strategy, or null when none is cached.
     */
    S get(Class<?> mappedClass, AttributeNamingStrategy strategy) {
        Bindings<S> bindings = schemas.get(mappedClass);
        if (bindings == null) {
            return null;
        }
        return bindings.get(strategy);
    }

    /**
     * Stores the schema when the class and strategy have no entry.
     * <p>
     * Returns the schema that stays in the cache.
     */
    S putIfAbsent(Class<?> mappedClass, AttributeNamingStrategy strategy, S schema) {
        Bindings<S> bindings = schemas.computeIfAbsent(mappedClass, ignored -> new Bindings<>());
        return bindings.putIfAbsent(strategy, schema);
    }

    /**
     * Removes every cached schema.
     */
    void clear() {
        schemas.clear();
    }

    private static final class Bindings<S> {
        private S withoutStrategy;
        private final List<StrategySchema<S>> withStrategy = new ArrayList<>();

        private synchronized S get(AttributeNamingStrategy strategy) {
            return lookup(strategy);
        }

        private synchronized S putIfAbsent(AttributeNamingStrategy strategy, S schema) {
            S existing = lookup(strategy);
            if (existing != null) {
                return existing;
            }
            if (strategy == null) {
                withoutStrategy = schema;
                return schema;
            }
            withStrategy.add(new StrategySchema<>(new WeakReference<>(strategy), schema));
            return schema;
        }

        private synchronized S lookup(AttributeNamingStrategy strategy) {
            withStrategy.removeIf(entry -> entry.strategy.get() == null);
            if (strategy == null) {
                return withoutStrategy;
            }
            for (StrategySchema<S> entry : withStrategy) {
                if (entry.strategy.get() == strategy) {
                    return entry.schema;
                }
            }
            return null;
        }
    }

    private static final class StrategySchema<S> {
        private final WeakReference<AttributeNamingStrategy> strategy;
        private final S schema;

        private StrategySchema(WeakReference<AttributeNamingStrategy> strategy, S schema) {
            this.strategy = strategy;
            this.schema = schema;
        }
    }
}
