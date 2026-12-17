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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.invoke.MethodHandles;
import org.junit.jupiter.api.Test;

/**
 * Checks that an existing custom immutable builder still compiles.
 */
class ImmutableTableSchemaParamsTest {

    @Test
    void attributeNamingStrategy_whenCustomBuilderOmitsIt_throwsUnsupportedOperationException() {
        ImmutableTableSchemaParams.Builder<String> builder = new LegacyImmutableBuilder<>(String.class);

        assertThatThrownBy(() -> builder.attributeNamingStrategy(name -> name))
            .isInstanceOf(UnsupportedOperationException.class)
            .hasMessageContaining("attribute naming strategies");
    }

    @Test
    void build_whenCustomBuilderSetsClassAndLookup_returnsThoseValues() {
        MethodHandles.Lookup lookup = MethodHandles.lookup();

        ImmutableTableSchemaParams<String> params = new LegacyImmutableBuilder<>(String.class)
            .immutableClass(String.class)
            .lookup(lookup)
            .build();

        assertThat(params.immutableClass()).isEqualTo(String.class);
        assertThat(params.lookup()).isSameAs(lookup);
    }

    @Test
    void attributeNamingStrategy_whenSdkBuilder_storesTheStrategy() {
        AttributeNamingStrategy strategy = name -> name;

        ImmutableTableSchemaParams<String> params = ImmutableTableSchemaParams.builder(String.class)
                                                                               .attributeNamingStrategy(strategy)
                                                                               .build();

        assertThat(params.attributeNamingStrategy()).isSameAs(strategy);
    }

    @Test
    void attributeNamingStrategy_whenOmitted_staysNull() {
        ImmutableTableSchemaParams<String> params = ImmutableTableSchemaParams.builder(String.class).build();

        assertThat(params.attributeNamingStrategy()).isNull();
    }

    @Test
    void toBuilder_whenStrategyIsSet_keepsThatStrategy() {
        AttributeNamingStrategy strategy = name -> name;
        ImmutableTableSchemaParams<String> params = ImmutableTableSchemaParams.builder(String.class)
                                                                               .attributeNamingStrategy(strategy)
                                                                               .build();

        assertThat(params.toBuilder().build().attributeNamingStrategy()).isSameAs(strategy);
    }

    @Test
    void attributeNamingStrategy_whenSetToNull_clearsTheStrategy() {
        AttributeNamingStrategy strategy = name -> name;
        ImmutableTableSchemaParams<String> params = ImmutableTableSchemaParams.builder(String.class)
                                                                               .attributeNamingStrategy(strategy)
                                                                               .attributeNamingStrategy(null)
                                                                               .build();

        assertThat(params.attributeNamingStrategy()).isNull();
    }

    /**
     * Implements only the builder methods that existed before attribute naming strategies.
     */
    private static final class LegacyImmutableBuilder<T> implements ImmutableTableSchemaParams.Builder<T> {
        private final ImmutableTableSchemaParams.Builder<T> delegate;

        private LegacyImmutableBuilder(Class<T> immutableClass) {
            this.delegate = ImmutableTableSchemaParams.builder(immutableClass);
        }

        @Override
        public ImmutableTableSchemaParams.Builder<T> immutableClass(Class<T> immutableClass) {
            delegate.immutableClass(immutableClass);
            return this;
        }

        @Override
        public ImmutableTableSchemaParams.Builder<T> lookup(MethodHandles.Lookup lookup) {
            delegate.lookup(lookup);
            return this;
        }

        @Override
        public ImmutableTableSchemaParams<T> build() {
            return delegate.build();
        }
    }
}
