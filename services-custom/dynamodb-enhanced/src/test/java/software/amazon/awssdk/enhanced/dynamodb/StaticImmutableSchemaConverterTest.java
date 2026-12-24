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

package software.amazon.awssdk.enhanced.dynamodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static software.amazon.awssdk.enhanced.dynamodb.mapper.StaticAttributeTags.primaryPartitionKey;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.CustomStringConverter;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.LinkedListConverter;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.ObjectProvider;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.ObjectStringConverter;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.UnsupportedMemberProvider;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.UnsupportedStringConverter;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.UnsupportedType;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.InstantAsStringAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.mapper.StaticImmutableTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.mapper.StaticTableSchema;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Tests converter selection and item conversion for static immutable table schemas.
 * <p>
 * The tests cover a scalar round trip, null handling, configured provider precedence, attribute converters, empty
 * provider lists, and a member provider that does not apply to an enclosing list.
 */
public class StaticImmutableSchemaConverterTest {

    @Test
    @DisplayName("Instant attribute selects InstantAsStringAttributeConverter and round-trips the input")
    void converterForAttribute_whenInstantValue_selectsInstantConverterAndRebuildsEqualValue() {
        Instant input = Instant.parse("2020-01-02T03:04:05Z");
        InstantItem item = InstantItem.builder().id("id-1").value(input).build();
        EnhancedType<Instant> type = EnhancedType.of(Instant.class);

        StaticImmutableTableSchema<InstantItem, InstantItem.Builder> schema =
            StaticImmutableTableSchema.builder(InstantItem.class, InstantItem.Builder.class)
                .newItemBuilder(InstantItem.Builder::new, InstantItem.Builder::build)
                .addAttribute(EnhancedType.of(String.class), a -> a.name("id")
                    .getter(InstantItem::id).setter(InstantItem.Builder::id).tags(primaryPartitionKey()))
                .addAttribute(type, a -> a.name("value")
                    .getter(InstantItem::value).setter(InstantItem.Builder::value))
                .build();

        Map<String, AttributeValue> map = schema.itemToMap(item, true);
        InstantItem read = schema.mapToItem(map);

        assertThat(schema.converterForAttribute("value")).isInstanceOf(InstantAsStringAttributeConverter.class);
        assertThat(schema.converterForAttribute("value").attributeValueType()).isEqualTo(AttributeValueType.S);
        assertThat(read.value()).isEqualTo(input);
    }

    @Test
    @DisplayName("Null string is stored as DynamoDB NULL when ignore-nulls is false")
    void itemToMap_whenNullStringIgnoreNullsFalse_containsNulValue() {
        StringItem item = StringItem.builder().id("id-1").build();

        Map<String, AttributeValue> map = stringSchema().itemToMap(item, false);

        assertThat(map).containsEntry("value", AttributeValue.fromNul(true));
    }

    @Test
    @DisplayName("Null string is omitted when ignore-nulls is true")
    void itemToMap_whenNullStringIgnoreNullsTrue_omitsValue() {
        StringItem item = StringItem.builder().id("id-1").build();

        Map<String, AttributeValue> map = stringSchema().itemToMap(item, true);

        assertThat(map).doesNotContainKey("value");
    }

    @Test
    @DisplayName("DynamoDB NULL is skipped on read and leaves the builder method uncalled")
    void mapToItem_whenNulValue_doesNotCallBuilderMethodAndLeavesValueNull() {
        AtomicInteger valueCalls = new AtomicInteger();
        StaticImmutableTableSchema<StringItem, StringItem.Builder> schema =
            StaticImmutableTableSchema.builder(StringItem.class, StringItem.Builder.class)
                .newItemBuilder(StringItem.Builder::new, StringItem.Builder::build)
                .addAttribute(EnhancedType.of(String.class), a -> a.name("id")
                    .getter(StringItem::id).setter(StringItem.Builder::id).tags(primaryPartitionKey()))
                .addAttribute(EnhancedType.of(String.class), a -> a.name("value")
                    .getter(StringItem::value)
                    .setter((builder, value) -> {
                        valueCalls.incrementAndGet();
                        builder.value(value);
                    }))
                .build();
        Map<String, AttributeValue> map = new LinkedHashMap<>();
        map.put("id", AttributeValue.fromS("id-1"));
        map.put("value", AttributeValue.fromNul(true));

        StringItem read = schema.mapToItem(map);

        assertThat(read).isNotNull();
        assertThat(valueCalls.get()).isZero();
        assertThat(read.value()).isNull();
    }

    @Test
    @DisplayName("Attribute-level ObjectStringConverter intercepts Object without consulting the provider")
    void converterForAttribute_whenObjectStringConverter_skipsProviderAndBuilderReceivesConverterValue() {
        ObjectItem item = ObjectItem.builder().value("x").build();
        EnhancedType<Object> type = EnhancedType.of(Object.class);
        ObjectProvider provider = new ObjectProvider();

        StaticImmutableTableSchema<ObjectItem, ObjectItem.Builder> schema =
            StaticImmutableTableSchema.builder(ObjectItem.class, ObjectItem.Builder.class)
                .newItemBuilder(ObjectItem.Builder::new, ObjectItem.Builder::build)
                .attributeConverterProviders(provider, DefaultAttributeConverterProvider.create())
                .addAttribute(type, a -> a.name("value")
                    .getter(ObjectItem::value).setter(ObjectItem.Builder::value).tags(primaryPartitionKey())
                    .attributeConverter(new ObjectStringConverter()))
                .build();

        Map<String, AttributeValue> map = schema.itemToMap(item, true);
        ObjectItem read = schema.mapToItem(map);

        assertThat(schema.converterForAttribute("value")).isInstanceOf(ObjectStringConverter.class);
        assertThat(schema.converterForAttribute("value").attributeValueType()).isEqualTo(AttributeValueType.S);
        assertThat(provider.requestedTypes()).doesNotContain(type);
        assertThat(map.get("value").s()).isEqualTo("custom:x");
        assertThat(read.value()).isEqualTo("x");
    }

    @Test
    @DisplayName("Attribute-level UnsupportedStringConverter intercepts an unsupported class")
    void converterForAttribute_whenUnsupportedStringConverter_rebuildsEqualValue() {
        UnsupportedType input = new UnsupportedType("x");
        UnsupportedItem item = UnsupportedItem.builder().value(input).build();
        EnhancedType<UnsupportedType> type = EnhancedType.of(UnsupportedType.class);

        StaticImmutableTableSchema<UnsupportedItem, UnsupportedItem.Builder> schema =
            StaticImmutableTableSchema.builder(UnsupportedItem.class, UnsupportedItem.Builder.class)
                .newItemBuilder(UnsupportedItem.Builder::new, UnsupportedItem.Builder::build)
                .addAttribute(type, a -> a.name("value")
                    .getter(UnsupportedItem::value).setter(UnsupportedItem.Builder::value)
                    .tags(primaryPartitionKey())
                    .attributeConverter(new UnsupportedStringConverter()))
                .build();

        Map<String, AttributeValue> map = schema.itemToMap(item, true);
        UnsupportedItem read = schema.mapToItem(map);

        assertThat(schema.converterForAttribute("value")).isInstanceOf(UnsupportedStringConverter.class);
        assertThat(schema.converterForAttribute("value").attributeValueType()).isEqualTo(AttributeValueType.S);
        assertThat(map.get("value").s()).isEqualTo("custom:x");
        assertThat(read.value()).isEqualTo(input);
    }

    @Test
    @DisplayName("Attribute-level LinkedListConverter intercepts a captured LinkedList type")
    void converterForAttribute_whenLinkedListConverter_builderReceivesLinkedList() {
        LinkedList<String> input = new LinkedList<>(Arrays.asList("a", "b"));
        LinkedListItem item = LinkedListItem.builder().id("id-1").value(input).build();
        EnhancedType<LinkedList<String>> type = new EnhancedType<LinkedList<String>>() {
        };
        AtomicReference<Object> assigned = new AtomicReference<>();

        StaticImmutableTableSchema<LinkedListItem, LinkedListItem.Builder> schema =
            StaticImmutableTableSchema.builder(LinkedListItem.class, LinkedListItem.Builder.class)
                .newItemBuilder(LinkedListItem.Builder::new, LinkedListItem.Builder::build)
                .addAttribute(EnhancedType.of(String.class), a -> a.name("id")
                    .getter(LinkedListItem::id).setter(LinkedListItem.Builder::id)
                    .tags(primaryPartitionKey()))
                .addAttribute(type, a -> a.name("value")
                    .getter(LinkedListItem::value)
                    .setter((builder, value) -> {
                        assigned.set(value);
                        builder.value(value);
                    })
                    .attributeConverter(new LinkedListConverter()))
                .build();

        Map<String, AttributeValue> map = schema.itemToMap(item, true);
        schema.mapToItem(map);

        assertThat(schema.converterForAttribute("value")).isInstanceOf(LinkedListConverter.class);
        assertThat(schema.converterForAttribute("value").type()).isEqualTo(type);
        assertThat(assigned.get()).isInstanceOf(LinkedList.class);
    }

    @Test
    @DisplayName("Empty providers fail without an attribute converter")
    void build_whenEmptyProvidersWithoutAttributeConverter_throwsNullPointerException() {
        EnhancedType<String> type = EnhancedType.of(String.class);

        assertThatThrownBy(() -> StaticImmutableTableSchema.builder(StringItem.class, StringItem.Builder.class)
            .newItemBuilder(StringItem.Builder::new, StringItem.Builder::build)
            .attributeConverterProviders(Collections.emptyList())
            .addAttribute(type, a -> a.name("value")
                .getter(StringItem::value).setter(StringItem.Builder::value).tags(primaryPartitionKey()))
            .build())
            .isInstanceOf(NullPointerException.class)
            .satisfies(ex -> assertThat(ex.getMessage() == null || ex.getMessage().contains("null")).isTrue());
    }

    @Test
    @DisplayName("Attribute-level CustomStringConverter survives empty providers")
    void itemToMap_whenEmptyProvidersWithCustomStringConverter_writesCustomText() {
        StringItem item = StringItem.builder().value("text").build();
        EnhancedType<String> type = EnhancedType.of(String.class);

        StaticImmutableTableSchema<StringItem, StringItem.Builder> schema =
            StaticImmutableTableSchema.builder(StringItem.class, StringItem.Builder.class)
                .newItemBuilder(StringItem.Builder::new, StringItem.Builder::build)
                .attributeConverterProviders(Collections.emptyList())
                .addAttribute(type, a -> a.name("value")
                    .getter(StringItem::value).setter(StringItem.Builder::value).tags(primaryPartitionKey())
                    .attributeConverter(new CustomStringConverter()))
                .build();

        Map<String, AttributeValue> map = schema.itemToMap(item, true);
        StringItem read = schema.mapToItem(map);

        assertThat(schema.converterForAttribute("value")).isInstanceOf(CustomStringConverter.class);
        assertThat(schema.converterForAttribute("value").attributeValueType()).isEqualTo(AttributeValueType.S);
        assertThat(map.get("value").s()).isEqualTo("custom:text");
        assertThat(read.value()).isEqualTo("text");
    }

    @Test
    @DisplayName("Custom member converter is not consulted for an enclosing list token")
    void build_whenListOfUnsupportedWithMemberProvider_throwsConverterNotFoundForMemberType() {
        EnhancedType<List<UnsupportedType>> type = EnhancedType.listOf(UnsupportedType.class);
        UnsupportedMemberProvider custom = new UnsupportedMemberProvider();

        assertThatThrownBy(() ->
            StaticImmutableTableSchema.builder(UnsupportedListItem.class, UnsupportedListItem.Builder.class)
                .newItemBuilder(UnsupportedListItem.Builder::new, UnsupportedListItem.Builder::build)
                .attributeConverterProviders(custom, DefaultAttributeConverterProvider.create())
                .addAttribute(type, a -> a.name("value")
                    .getter(UnsupportedListItem::value).setter(UnsupportedListItem.Builder::value))
                .build())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(String.valueOf(EnhancedType.of(UnsupportedType.class)));
        assertThat(custom.requestedTypes()).containsExactly(type);
    }

    private static StaticImmutableTableSchema<StringItem, StringItem.Builder> stringSchema() {
        return StaticImmutableTableSchema.builder(StringItem.class, StringItem.Builder.class)
            .newItemBuilder(StringItem.Builder::new, StringItem.Builder::build)
            .addAttribute(EnhancedType.of(String.class), a -> a.name("id")
                .getter(StringItem::id).setter(StringItem.Builder::id).tags(primaryPartitionKey()))
            .addAttribute(EnhancedType.of(String.class), a -> a.name("value")
                .getter(StringItem::value).setter(StringItem.Builder::value))
            .build();
    }

    static final class InstantItem {
        private final String id;
        private final Instant value;

        private InstantItem(Builder b) {
            this.id = b.id;
            this.value = b.value;
        }

        public static Builder builder() {
            return new Builder();
        }

        public String id() {
            return id;
        }

        public Instant value() {
            return value;
        }

        public static final class Builder {
            private String id;
            private Instant value;

            public Builder() {
            }

            public Builder id(String id) {
                this.id = id;
                return this;
            }

            public Builder value(Instant value) {
                this.value = value;
                return this;
            }

            public InstantItem build() {
                return new InstantItem(this);
            }
        }
    }

    static final class StringItem {
        private final String id;
        private final String value;

        private StringItem(Builder b) {
            this.id = b.id;
            this.value = b.value;
        }

        public static Builder builder() {
            return new Builder();
        }

        public String id() {
            return id;
        }

        public String value() {
            return value;
        }

        public static final class Builder {
            private String id;
            private String value;

            public Builder() {
            }

            public Builder id(String id) {
                this.id = id;
                return this;
            }

            public Builder value(String value) {
                this.value = value;
                return this;
            }

            public StringItem build() {
                return new StringItem(this);
            }
        }
    }

    static final class ObjectItem {
        private final String id;
        private final Object value;

        private ObjectItem(Builder b) {
            this.id = b.id;
            this.value = b.value;
        }

        public static Builder builder() {
            return new Builder();
        }

        public String id() {
            return id;
        }

        public Object value() {
            return value;
        }

        public static final class Builder {
            private String id;
            private Object value;

            public Builder() {
            }

            public Builder id(String id) {
                this.id = id;
                return this;
            }

            public Builder value(Object value) {
                this.value = value;
                return this;
            }

            public ObjectItem build() {
                return new ObjectItem(this);
            }
        }
    }

    static final class UnsupportedItem {
        private final String id;
        private final UnsupportedType value;

        private UnsupportedItem(Builder b) {
            this.id = b.id;
            this.value = b.value;
        }

        public static Builder builder() {
            return new Builder();
        }

        public String id() {
            return id;
        }

        public UnsupportedType value() {
            return value;
        }

        public static final class Builder {
            private String id;
            private UnsupportedType value;

            public Builder() {
            }

            public Builder id(String id) {
                this.id = id;
                return this;
            }

            public Builder value(UnsupportedType value) {
                this.value = value;
                return this;
            }

            public UnsupportedItem build() {
                return new UnsupportedItem(this);
            }
        }
    }

    static final class LinkedListItem {
        private final String id;
        private final LinkedList<String> value;

        private LinkedListItem(Builder b) {
            this.id = b.id;
            this.value = b.value;
        }

        public static Builder builder() {
            return new Builder();
        }

        public String id() {
            return id;
        }

        public LinkedList<String> value() {
            return value;
        }

        public static final class Builder {
            private String id;
            private LinkedList<String> value;

            public Builder() {
            }

            public Builder id(String id) {
                this.id = id;
                return this;
            }

            public Builder value(LinkedList<String> value) {
                this.value = value;
                return this;
            }

            public LinkedListItem build() {
                return new LinkedListItem(this);
            }
        }
    }

    static final class UnsupportedListItem {
        private final String id;
        private final List<UnsupportedType> value;

        private UnsupportedListItem(Builder b) {
            this.id = b.id;
            this.value = b.value;
        }

        public static Builder builder() {
            return new Builder();
        }

        public String id() {
            return id;
        }

        public List<UnsupportedType> value() {
            return value;
        }

        public static final class Builder {
            private String id;
            private List<UnsupportedType> value;

            public Builder() {
            }

            public Builder id(String id) {
                this.id = id;
                return this;
            }

            public Builder value(List<UnsupportedType> value) {
                this.value = value;
                return this;
            }

            public UnsupportedListItem build() {
                return new UnsupportedListItem(this);
            }
        }
    }
}
