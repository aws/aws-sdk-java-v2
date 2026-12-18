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

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.CustomStringConverter;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.HashMapConverter;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.ObjectProvider;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.ObjectStringConverter;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.ReturningNullProvider;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.UnsupportedMemberProvider;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.UnsupportedStringConverter;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.UnsupportedType;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.UuidAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.mapper.StaticTableSchema;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Tests converter selection and item conversion for static table schemas.
 * <p>
 * The tests cover a scalar round trip, null handling, configured provider precedence, attribute converters, empty
 * provider lists, and a member provider that does not apply to an enclosing map.
 */
public class StaticSchemaConverterTest {

    @Test
    @DisplayName("UUID attribute selects UuidAttributeConverter and round-trips the input")
    void converterForAttribute_whenUuidValue_selectsUuidConverterAndReadsEqualValue() {
        UUID input = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
        UuidItem item = new UuidItem();
        item.setId("id-1");
        item.setValue(input);
        EnhancedType<UUID> type = EnhancedType.of(UUID.class);

        StaticTableSchema<UuidItem> schema = StaticTableSchema.builder(UuidItem.class)
            .newItemSupplier(UuidItem::new)
            .addAttribute(EnhancedType.of(String.class), a -> a.name("id")
                .getter(UuidItem::getId).setter(UuidItem::setId).tags(primaryPartitionKey()))
            .addAttribute(type, a -> a.name("value")
                .getter(UuidItem::getValue).setter(UuidItem::setValue))
            .build();

        Map<String, AttributeValue> map = schema.itemToMap(item, true);
        UuidItem read = schema.mapToItem(map);

        assertThat(schema.converterForAttribute("value")).isInstanceOf(UuidAttributeConverter.class);
        assertThat(schema.converterForAttribute("value").attributeValueType()).isEqualTo(AttributeValueType.S);
        assertThat(read.getValue()).isEqualTo(input);
    }

    @Test
    @DisplayName("Null string is stored as DynamoDB NULL when ignore-nulls is false")
    void itemToMap_whenNullStringIgnoreNullsFalse_containsNulValue() {
        StringItem item = new StringItem();
        item.setId("id-1");
        StaticTableSchema<StringItem> schema = stringSchema();

        Map<String, AttributeValue> map = schema.itemToMap(item, false);

        assertThat(map).containsEntry("value", AttributeValue.fromNul(true));
    }

    @Test
    @DisplayName("Null string is omitted when ignore-nulls is true")
    void itemToMap_whenNullStringIgnoreNullsTrue_omitsValue() {
        StringItem item = new StringItem();
        item.setId("id-1");
        StaticTableSchema<StringItem> schema = stringSchema();

        Map<String, AttributeValue> map = schema.itemToMap(item, true);

        assertThat(map).doesNotContainKey("value");
    }

    @Test
    @DisplayName("DynamoDB NULL is skipped on read and leaves the setter uncalled")
    void mapToItem_whenNulValue_doesNotCallSetterAndLeavesValueNull() {
        AtomicInteger setterCalls = new AtomicInteger();
        StaticTableSchema<StringItem> schema = StaticTableSchema.builder(StringItem.class)
            .newItemSupplier(StringItem::new)
            .addAttribute(EnhancedType.of(String.class), a -> a.name("id")
                .getter(StringItem::getId).setter(StringItem::setId).tags(primaryPartitionKey()))
            .addAttribute(EnhancedType.of(String.class), a -> a.name("value")
                .getter(StringItem::getValue)
                .setter((item, value) -> {
                    setterCalls.incrementAndGet();
                    item.setValue(value);
                }))
            .build();
        Map<String, AttributeValue> map = new LinkedHashMap<>();
        map.put("id", AttributeValue.fromS("id-1"));
        map.put("value", AttributeValue.fromNul(true));

        StringItem read = schema.mapToItem(map);

        assertThat(read).isNotNull();
        assertThat(setterCalls.get()).isZero();
        assertThat(read.getValue()).isNull();
    }

    @Test
    @DisplayName("Custom provider intercepts a captured HashMap token before the default")
    void build_whenHashMapProviderBeforeDefault_selectsHashMapConverter() {
        HashMap<String, Integer> input = new HashMap<>();
        input.put("a", 1);
        HashMapItem item = new HashMapItem();
        item.setId("id-1");
        item.setValue(input);
        EnhancedType<HashMap<String, Integer>> type = new EnhancedType<HashMap<String, Integer>>() {
        };
        ExactTypeProvider custom = new ExactTypeProvider(type, new HashMapConverter());
        AtomicReference<Object> assigned = new AtomicReference<>();

        StaticTableSchema<HashMapItem> schema = StaticTableSchema.builder(HashMapItem.class)
            .newItemSupplier(HashMapItem::new)
            .attributeConverterProviders(custom, DefaultAttributeConverterProvider.create())
            .addAttribute(EnhancedType.of(String.class), a -> a.name("id")
                .getter(HashMapItem::getId).setter(HashMapItem::setId).tags(primaryPartitionKey()))
            .addAttribute(type, a -> a.name("value")
                .getter(HashMapItem::getValue)
                .setter((model, value) -> {
                    assigned.set(value);
                    model.setValue(value);
                }))
            .build();

        Map<String, AttributeValue> map = schema.itemToMap(item, true);
        schema.mapToItem(map);

        assertThat(custom.requestCountFor(type)).isEqualTo(2);
        assertThat(schema.converterForAttribute("value")).isInstanceOf(HashMapConverter.class);
        assertThat(schema.converterForAttribute("value").attributeValueType()).isEqualTo(AttributeValueType.M);
        assertThat(assigned.get()).isInstanceOf(HashMap.class);
    }

    @Test
    @DisplayName("Attribute-level converter intercepts a schema-bearing Object token")
    void build_whenDocumentObjectWithAttributeConverter_skipsProvider() {
        ObjectItem item = new ObjectItem();
        item.setId("id-1");
        item.setValue("x");
        TableSchema<Object> objectSchema =
            StaticTableSchema.builder(Object.class).newItemSupplier(Object::new).build();
        EnhancedType<Object> type = EnhancedType.documentOf(Object.class, objectSchema);
        ReturningNullProvider provider = new ReturningNullProvider();
        AtomicReference<Object> assigned = new AtomicReference<>();

        StaticTableSchema<ObjectItem> schema = StaticTableSchema.builder(ObjectItem.class)
            .newItemSupplier(ObjectItem::new)
            .attributeConverterProviders(provider, DefaultAttributeConverterProvider.create())
            .addAttribute(EnhancedType.of(String.class), a -> a.name("id")
                .getter(ObjectItem::getId).setter(ObjectItem::setId).tags(primaryPartitionKey()))
            .addAttribute(type, a -> a.name("value")
                .getter(ObjectItem::getValue)
                .setter((model, value) -> {
                    assigned.set(value);
                    model.setValue(value);
                })
                .attributeConverter(new ObjectStringConverter()))
            .build();

        Map<String, AttributeValue> map = schema.itemToMap(item, true);
        schema.mapToItem(map);

        assertThat(provider.requestedTypes()).doesNotContain(type);
        assertThat(schema.converterForAttribute("value")).isInstanceOf(ObjectStringConverter.class);
        assertThat(schema.converterForAttribute("value").attributeValueType()).isEqualTo(AttributeValueType.S);
        assertThat(map.get("value").s()).isEqualTo("custom:x");
        assertThat(assigned.get()).isEqualTo("x");
    }

    @Test
    @DisplayName("Attribute-level ObjectStringConverter intercepts Object without consulting the provider")
    void converterForAttribute_whenObjectStringConverter_skipsProviderAndReadsConverterValue() {
        ObjectItem item = new ObjectItem();
        item.setValue("x");
        EnhancedType<Object> type = EnhancedType.of(Object.class);
        ObjectProvider provider = new ObjectProvider();

        StaticTableSchema<ObjectItem> schema = StaticTableSchema.builder(ObjectItem.class)
            .newItemSupplier(ObjectItem::new)
            .attributeConverterProviders(provider, DefaultAttributeConverterProvider.create())
            .addAttribute(type, a -> a.name("value")
                .getter(ObjectItem::getValue).setter(ObjectItem::setValue).tags(primaryPartitionKey())
                .attributeConverter(new ObjectStringConverter()))
            .build();

        Map<String, AttributeValue> map = schema.itemToMap(item, true);
        ObjectItem read = schema.mapToItem(map);

        assertThat(schema.converterForAttribute("value")).isInstanceOf(ObjectStringConverter.class);
        assertThat(schema.converterForAttribute("value").attributeValueType()).isEqualTo(AttributeValueType.S);
        assertThat(provider.requestedTypes()).doesNotContain(type);
        assertThat(map.get("value").s()).isEqualTo("custom:x");
        assertThat(read.getValue()).isEqualTo("x");
    }

    @Test
    @DisplayName("Attribute-level UnsupportedStringConverter intercepts an unsupported class")
    void converterForAttribute_whenUnsupportedStringConverter_readsEqualValue() {
        UnsupportedType input = new UnsupportedType("x");
        UnsupportedItem item = new UnsupportedItem();
        item.setValue(input);
        EnhancedType<UnsupportedType> type = EnhancedType.of(UnsupportedType.class);

        StaticTableSchema<UnsupportedItem> schema = StaticTableSchema.builder(UnsupportedItem.class)
            .newItemSupplier(UnsupportedItem::new)
            .addAttribute(type, a -> a.name("value")
                .getter(UnsupportedItem::getValue).setter(UnsupportedItem::setValue)
                .tags(primaryPartitionKey())
                .attributeConverter(new UnsupportedStringConverter()))
            .build();

        Map<String, AttributeValue> map = schema.itemToMap(item, true);
        UnsupportedItem read = schema.mapToItem(map);

        assertThat(schema.converterForAttribute("value")).isInstanceOf(UnsupportedStringConverter.class);
        assertThat(schema.converterForAttribute("value").attributeValueType()).isEqualTo(AttributeValueType.S);
        assertThat(map.get("value").s()).isEqualTo("custom:x");
        assertThat(read.getValue()).isEqualTo(input);
    }

    @Test
    @DisplayName("Attribute-level HashMapConverter intercepts a captured HashMap type")
    void converterForAttribute_whenHashMapConverter_setterReceivesHashMap() {
        HashMap<String, Integer> input = new HashMap<>();
        input.put("a", 1);
        HashMapItem item = new HashMapItem();
        item.setId("id-1");
        item.setValue(input);
        EnhancedType<HashMap<String, Integer>> type = new EnhancedType<HashMap<String, Integer>>() {
        };
        AtomicReference<Object> assigned = new AtomicReference<>();

        StaticTableSchema<HashMapItem> schema = StaticTableSchema.builder(HashMapItem.class)
            .newItemSupplier(HashMapItem::new)
            .addAttribute(EnhancedType.of(String.class), a -> a.name("id")
                .getter(HashMapItem::getId).setter(HashMapItem::setId).tags(primaryPartitionKey()))
            .addAttribute(type, a -> a.name("value")
                .getter(HashMapItem::getValue)
                .setter((model, value) -> {
                    assigned.set(value);
                    model.setValue(value);
                })
                .attributeConverter(new HashMapConverter()))
            .build();

        Map<String, AttributeValue> map = schema.itemToMap(item, true);
        schema.mapToItem(map);

        assertThat(schema.converterForAttribute("value")).isInstanceOf(HashMapConverter.class);
        assertThat(schema.converterForAttribute("value").type()).isEqualTo(type);
        assertThat(assigned.get()).isInstanceOf(HashMap.class);
    }

    @Test
    @DisplayName("Empty providers fail without an attribute converter")
    void build_whenEmptyProvidersWithoutAttributeConverter_throwsNullPointerException() {
        EnhancedType<String> type = EnhancedType.of(String.class);

        assertThatThrownBy(() -> StaticTableSchema.builder(StringItem.class)
            .newItemSupplier(StringItem::new)
            .attributeConverterProviders(Collections.emptyList())
            .addAttribute(type, a -> a.name("value")
                .getter(StringItem::getValue).setter(StringItem::setValue).tags(primaryPartitionKey()))
            .build())
            .isInstanceOf(NullPointerException.class)
            .satisfies(ex -> assertThat(ex.getMessage() == null || ex.getMessage().contains("null")).isTrue());
    }

    @Test
    @DisplayName("Attribute-level CustomStringConverter survives empty providers")
    void itemToMap_whenEmptyProvidersWithCustomStringConverter_writesCustomText() {
        StringItem item = new StringItem();
        item.setValue("text");
        EnhancedType<String> type = EnhancedType.of(String.class);

        StaticTableSchema<StringItem> schema = StaticTableSchema.builder(StringItem.class)
            .newItemSupplier(StringItem::new)
            .attributeConverterProviders(Collections.emptyList())
            .addAttribute(type, a -> a.name("value")
                .getter(StringItem::getValue).setter(StringItem::setValue).tags(primaryPartitionKey())
                .attributeConverter(new CustomStringConverter()))
            .build();

        Map<String, AttributeValue> map = schema.itemToMap(item, true);
        StringItem read = schema.mapToItem(map);

        assertThat(schema.converterForAttribute("value")).isInstanceOf(CustomStringConverter.class);
        assertThat(schema.converterForAttribute("value").attributeValueType()).isEqualTo(AttributeValueType.S);
        assertThat(map.get("value").s()).isEqualTo("custom:text");
        assertThat(read.getValue()).isEqualTo("text");
    }

    @Test
    @DisplayName("Custom member converter is not consulted for an enclosing map token")
    void build_whenMapOfUnsupportedWithMemberProvider_throwsConverterNotFoundForMapType() {
        EnhancedType<Map<String, UnsupportedType>> type =
            EnhancedType.mapOf(String.class, UnsupportedType.class);
        UnsupportedMemberProvider custom = new UnsupportedMemberProvider();

        assertThatThrownBy(() -> StaticTableSchema.builder(UnsupportedMapItem.class)
            .newItemSupplier(UnsupportedMapItem::new)
            .attributeConverterProviders(custom, DefaultAttributeConverterProvider.create())
            .addAttribute(type, a -> a.name("value")
                .getter(UnsupportedMapItem::getValue).setter(UnsupportedMapItem::setValue))
            .build())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(String.valueOf(EnhancedType.of(UnsupportedType.class)));
        assertThat(custom.requestedTypes()).containsExactly(type);
    }

    private static StaticTableSchema<StringItem> stringSchema() {
        return StaticTableSchema.builder(StringItem.class)
            .newItemSupplier(StringItem::new)
            .addAttribute(EnhancedType.of(String.class), a -> a.name("id")
                .getter(StringItem::getId).setter(StringItem::setId).tags(primaryPartitionKey()))
            .addAttribute(EnhancedType.of(String.class), a -> a.name("value")
                .getter(StringItem::getValue).setter(StringItem::setValue))
            .build();
    }

    static final class UuidItem {
        private String id;
        private UUID value;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public UUID getValue() {
            return value;
        }

        public void setValue(UUID value) {
            this.value = value;
        }
    }

    static final class StringItem {
        private String id;
        private String value;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getValue() {
            return value;
        }

        public void setValue(String value) {
            this.value = value;
        }
    }

    static final class ObjectItem {
        private String id;
        private Object value;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public Object getValue() {
            return value;
        }

        public void setValue(Object value) {
            this.value = value;
        }
    }

    static final class UnsupportedItem {
        private String id;
        private UnsupportedType value;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public UnsupportedType getValue() {
            return value;
        }

        public void setValue(UnsupportedType value) {
            this.value = value;
        }
    }

    static final class HashMapItem {
        private String id;
        private HashMap<String, Integer> value;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public HashMap<String, Integer> getValue() {
            return value;
        }

        public void setValue(HashMap<String, Integer> value) {
            this.value = value;
        }
    }

    static final class UnsupportedMapItem {
        private String id;
        private Map<String, UnsupportedType> value;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public Map<String, UnsupportedType> getValue() {
            return value;
        }

        public void setValue(Map<String, UnsupportedType> value) {
            this.value = value;
        }
    }

    static final class ExactTypeProvider implements AttributeConverterProvider {
        private final EnhancedType<?> target;
        private final AttributeConverter<?> converter;
        private final List<EnhancedType<?>> requestedTypes = new ArrayList<>();

        ExactTypeProvider(EnhancedType<?> target, AttributeConverter<?> converter) {
            this.target = target;
            this.converter = converter;
        }

        int requestCountFor(EnhancedType<?> type) {
            int count = 0;
            for (EnhancedType<?> requestedType : requestedTypes) {
                if (type.equals(requestedType)) {
                    count++;
                }
            }
            return count;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> AttributeConverter<T> converterFor(EnhancedType<T> enhancedType) {
            requestedTypes.add(enhancedType);
            if (target.equals(enhancedType)) {
                return (AttributeConverter<T>) converter;
            }
            return null;
        }
    }
}
