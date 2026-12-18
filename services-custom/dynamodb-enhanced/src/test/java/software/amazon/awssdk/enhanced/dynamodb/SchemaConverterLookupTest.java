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

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.ObjectProvider;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.ObjectStringConverter;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.ReturningNullProvider;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.ThrowingProvider;
import software.amazon.awssdk.enhanced.dynamodb.ConverterProviderTestSupport.UnsupportedType;
import software.amazon.awssdk.enhanced.dynamodb.document.DocumentTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.document.EnhancedDocument;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.DocumentAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.ListAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.MapAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.SetAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.StringAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.mapper.BeanTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.mapper.ImmutableTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.mapper.StaticImmutableTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.mapper.StaticTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbImmutable;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Tests converter lookup shared by bean, immutable, static, static immutable, and document schemas.
 * <p>
 * Each method covers one lookup outcome. {@link TableSchemaType} supplies the schema that triggers the lookup.
 * Collection, set, map, list, enum, and nested document round trips run for every schema except document.
 */
public class SchemaConverterLookupTest {

    @BeforeEach
    void setUp() {
        clearSchemaCache(BeanTableSchema.class);
        clearSchemaCache(ImmutableTableSchema.class);
    }

    @ParameterizedTest
    @EnumSource(TableSchemaType.class)
    @DisplayName("An Object attribute has no default converter")
    void lookup_whenObjectHasNoConverter_throws(TableSchemaType schemaType) {
        assertThatThrownBy(schemaType::resolveObject)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(String.valueOf(EnhancedType.of(Object.class)));
    }

    @ParameterizedTest
    @EnumSource(TableSchemaType.class)
    @DisplayName("An unsupported attribute has no converter")
    void lookup_whenUnsupportedTypeHasNoConverter_throws(TableSchemaType schemaType) {
        assertThatThrownBy(schemaType::resolveUnsupported)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(String.valueOf(EnhancedType.of(UnsupportedType.class)));
    }

    @ParameterizedTest
    @EnumSource(TableSchemaType.class)
    @DisplayName("A custom provider listed first supplies the converter")
    void lookup_whenCustomProviderFirst_selectsCustomConverter(TableSchemaType schemaType) {
        assertThat(schemaType.customProviderFirst()).isInstanceOf(CustomTypeConverter.class);
    }

    @ParameterizedTest
    @EnumSource(TableSchemaType.class)
    @DisplayName("A null-returning provider falls through to the default converter")
    void lookup_whenNullProviderFirst_selectsDefaultStringConverter(TableSchemaType schemaType) {
        assertThat(schemaType.nullProviderThenDefault()).isInstanceOf(StringAttributeConverter.class);
    }

    @ParameterizedTest
    @EnumSource(TableSchemaType.class)
    @DisplayName("The default provider listed first blocks a later custom provider")
    void lookup_whenDefaultProviderFirst_throws(TableSchemaType schemaType) {
        assertThatThrownBy(schemaType::defaultProviderFirst)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(String.valueOf(EnhancedType.of(CustomType.class)));
    }

    @ParameterizedTest
    @EnumSource(TableSchemaType.class)
    @DisplayName("A throwing provider fails before the default provider is called")
    void lookup_whenThrowingProviderFirst_propagatesFailure(TableSchemaType schemaType) {
        assertThatThrownBy(schemaType::throwingProvider)
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Attribute converter provider failed while looking up " + EnhancedType.of(CustomType.class));
    }

    @ParameterizedTest
    @EnumSource(TableSchemaType.class)
    @DisplayName("A concrete collection class has no converter")
    void lookup_whenConcreteCollection_throws(TableSchemaType schemaType) {
        EnhancedType<ArrayList<String>> type = new EnhancedType<ArrayList<String>>() { };
        assertThatThrownBy(schemaType::resolveConcreteCollection)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(String.valueOf(type));
    }

    @ParameterizedTest
    @EnumSource(TableSchemaType.class)
    @DisplayName("An Object collection member has no converter")
    void lookup_whenObjectListMemberHasNoConverter_throws(TableSchemaType schemaType) {
        assertThatThrownBy(schemaType::resolveObjectListMember)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(String.valueOf(EnhancedType.of(Object.class)));
    }

    @ParameterizedTest
    @EnumSource(TableSchemaType.class)
    @DisplayName("A custom Object converter is used when the provider returns one")
    void lookup_whenObjectProviderReturnsConverter_selectsObjectConverter(TableSchemaType schemaType) {
        assertThat(schemaType.customObjectConverter()).isInstanceOf(ObjectStringConverter.class);
    }

    @ParameterizedTest
    @EnumSource(value = TableSchemaType.class, names = "DOCUMENT", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("A Collection of String is stored as SS and read as a LinkedHashSet")
    void lookup_whenStringCollection_selectsSetConverterAndReadsLinkedHashSet(TableSchemaType schemaType) {
        AttributeRoundTrip roundTrip = schemaType.stringCollection();

        Collection<String> values = castReadValue(roundTrip.readValue());

        assertThat(roundTrip.converter()).isInstanceOf(SetAttributeConverter.class);
        assertThat(roundTrip.converter().attributeValueType()).isEqualTo(AttributeValueType.SS);
        assertThat(values).isInstanceOf(LinkedHashSet.class)
                          .containsExactly("a", "b");
    }

    @ParameterizedTest
    @EnumSource(value = TableSchemaType.class, names = "DOCUMENT", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("A string set is stored as SS and read as a LinkedHashSet")
    void lookup_whenStringSet_selectsSetConverterAndReadsLinkedHashSet(TableSchemaType schemaType) {
        AttributeRoundTrip roundTrip = schemaType.stringSet();

        Set<String> values = castReadValue(roundTrip.readValue());

        assertThat(roundTrip.converter()).isInstanceOf(SetAttributeConverter.class);
        assertThat(roundTrip.converter().attributeValueType()).isEqualTo(AttributeValueType.SS);
        assertThat(values).isInstanceOf(LinkedHashSet.class)
                          .containsExactly("a", "b");
    }

    @ParameterizedTest
    @EnumSource(value = TableSchemaType.class, names = "DOCUMENT", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("A string-to-integer map is stored as M and read as a LinkedHashMap")
    void lookup_whenStringIntegerMap_selectsMapConverterAndReadsLinkedHashMap(TableSchemaType schemaType) {
        AttributeRoundTrip roundTrip = schemaType.stringIntegerMap();

        assertThat(roundTrip.converter()).isInstanceOf(MapAttributeConverter.class);
        assertThat(roundTrip.converter().attributeValueType()).isEqualTo(AttributeValueType.M);
        assertThat(roundTrip.readValue()).isEqualTo(stringIntegerMapInput())
                                         .isInstanceOf(LinkedHashMap.class);
    }

    @ParameterizedTest
    @EnumSource(value = TableSchemaType.class, names = "DOCUMENT", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("A string list with a duplicate is stored as L and read as an ArrayList")
    void lookup_whenStringList_selectsListConverterAndReadsArrayList(TableSchemaType schemaType) {
        AttributeRoundTrip roundTrip = schemaType.stringList();

        List<String> values = castReadValue(roundTrip.readValue());

        assertThat(roundTrip.converter()).isInstanceOf(ListAttributeConverter.class);
        assertThat(roundTrip.converter().attributeValueType()).isEqualTo(AttributeValueType.L);
        assertThat(values).isInstanceOf(ArrayList.class)
                          .containsExactly("a", "b", "a");
    }

    @ParameterizedTest
    @EnumSource(value = TableSchemaType.class, names = "DOCUMENT", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("An enum attribute selects EnumAttributeConverter and round-trips the name")
    void lookup_whenEnum_selectsEnumConverterAndReadsName(TableSchemaType schemaType) {
        AttributeRoundTrip roundTrip = schemaType.enumValue();

        assertThat(roundTrip.converter()).isInstanceOf(EnumAttributeConverter.class);
        assertThat(roundTrip.converter().attributeValueType()).isEqualTo(AttributeValueType.S);
        assertThat(roundTrip.stored().s()).isEqualTo("OPEN");
        assertThat(roundTrip.readValue()).isEqualTo(RoundTripEnum.OPEN);
    }

    @ParameterizedTest
    @EnumSource(value = TableSchemaType.class, names = "DOCUMENT", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("A nested document selects DocumentAttributeConverter and reads the nested name")
    void lookup_whenNestedDocument_selectsDocumentConverterAndReadsNestedValue(TableSchemaType schemaType) {
        AttributeRoundTrip roundTrip = schemaType.nestedDocument();

        assertThat(roundTrip.converter()).isInstanceOf(DocumentAttributeConverter.class);
        assertThat(roundTrip.converter().attributeValueType()).isEqualTo(AttributeValueType.M);
        assertThat(roundTrip.stored().m()).containsEntry("name", AttributeValue.fromS("doc"));
        assertThat(roundTrip.readValue()).isEqualTo("doc");
    }

    private static void clearSchemaCache(Class<?> schemaClass) {
        try {
            Method method = schemaClass.getDeclaredMethod("clearSchemaCache");
            method.setAccessible(true);
            method.invoke(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static <T, R> TableSchema<T> staticSchema(Class<T> itemClass,
                                                      Supplier<T> supplier,
                                                      EnhancedType<R> type,
                                                      Function<T, R> getter,
                                                      BiConsumer<T, R> setter,
                                                      AttributeConverterProvider... providers) {
        StaticTableSchema.Builder<T> builder = StaticTableSchema.builder(itemClass).newItemSupplier(supplier);
        if (providers.length > 0) {
            builder.attributeConverterProviders(providers);
        }
        return builder.addAttribute(type, attribute -> attribute.name("value").getter(getter).setter(setter)).build();
    }

    private static <T, B, R> TableSchema<T> immutableSchema(Class<T> itemClass,
                                                            Class<B> builderClass,
                                                            Supplier<B> newBuilder,
                                                            Function<B, T> build,
                                                            EnhancedType<R> type,
                                                            Function<T, R> getter,
                                                            BiConsumer<B, R> setter,
                                                            AttributeConverterProvider... providers) {
        StaticImmutableTableSchema.Builder<T, B> builder =
            StaticImmutableTableSchema.builder(itemClass, builderClass).newItemBuilder(newBuilder, build);
        if (providers.length > 0) {
            builder.attributeConverterProviders(providers);
        }
        return builder.addAttribute(type, attribute -> attribute.name("value").getter(getter).setter(setter)).build();
    }

    @SuppressWarnings("unchecked")
    private static void convertDocument(EnhancedType<?> type,
                                        Object value,
                                        AttributeConverterProvider... providers) {
        EnhancedDocument.Builder documentBuilder = EnhancedDocument.builder();
        if (providers.length > 0) {
            documentBuilder.attributeConverterProviders(providers);
        }
        EnhancedDocument document = documentBuilder.put("value", value, (EnhancedType<Object>) type).build();
        DocumentTableSchema.builder().build().itemToMap(document, false);
    }

    private static <T> AttributeRoundTrip roundTrip(TableSchema<T> schema, T item, Function<T, ?> readValue) {
        Map<String, AttributeValue> map = schema.itemToMap(item, true);
        T read = schema.mapToItem(map);
        return new AttributeRoundTrip(schema.converterForAttribute("value"), map.get("value"), readValue.apply(read));
    }

    private static <R> AttributeRoundTrip staticRoundTrip(EnhancedType<R> type, R input) {
        TableSchema<StaticObjectItem> schema = staticSchema(StaticObjectItem.class,
                                                            StaticObjectItem::new,
                                                            type,
                                                            item -> castReadValue(item.getValue()),
                                                            (item, value) -> item.setValue(value));
        StaticObjectItem item = new StaticObjectItem();
        item.setValue(input);
        return roundTrip(schema, item, StaticObjectItem::getValue);
    }

    private static <R> AttributeRoundTrip immutableRoundTrip(EnhancedType<R> type, R input) {
        TableSchema<ImmutableObjectItem> schema = immutableSchema(ImmutableObjectItem.class,
                                                                  ImmutableObjectItem.Builder.class,
                                                                  ImmutableObjectItem.Builder::new,
                                                                  ImmutableObjectItem.Builder::build,
                                                                  type,
                                                                  item -> castReadValue(item.value()),
                                                                  (builder, value) -> builder.value(value));
        ImmutableObjectItem item = new ImmutableObjectItem.Builder().value(input).build();
        return roundTrip(schema, item, ImmutableObjectItem::value);
    }

    private static AttributeRoundTrip staticNestedDocument() {
        NestedNameBean input = new NestedNameBean();
        input.setName("doc");
        AttributeRoundTrip roundTrip = staticRoundTrip(EnhancedType.documentOf(NestedNameBean.class, nestedNameSchema()),
                                                       input);
        NestedNameBean read = (NestedNameBean) roundTrip.readValue();
        return new AttributeRoundTrip(roundTrip.converter(), roundTrip.stored(), read.getName());
    }

    private static AttributeRoundTrip immutableNestedDocument() {
        NestedNameBean input = new NestedNameBean();
        input.setName("doc");
        AttributeRoundTrip roundTrip = immutableRoundTrip(EnhancedType.documentOf(NestedNameBean.class,
                                                                                  nestedNameSchema()),
                                                          input);
        NestedNameBean read = (NestedNameBean) roundTrip.readValue();
        return new AttributeRoundTrip(roundTrip.converter(), roundTrip.stored(), read.getName());
    }

    private static TableSchema<NestedNameBean> nestedNameSchema() {
        return StaticTableSchema.builder(NestedNameBean.class)
                                .newItemSupplier(NestedNameBean::new)
                                .addAttribute(EnhancedType.of(String.class),
                                              attribute -> attribute.name("name")
                                                                    .getter(NestedNameBean::getName)
                                                                    .setter(NestedNameBean::setName))
                                .build();
    }

    private static LinkedHashSet<String> stringSetInput() {
        LinkedHashSet<String> input = new LinkedHashSet<>();
        input.add("a");
        input.add("b");
        return input;
    }

    private static ArrayList<String> stringListInput() {
        ArrayList<String> input = new ArrayList<>();
        input.add("a");
        input.add("b");
        input.add("a");
        return input;
    }

    private static LinkedHashMap<String, Integer> stringIntegerMapInput() {
        LinkedHashMap<String, Integer> input = new LinkedHashMap<>();
        input.put("a", 1);
        input.put("b", 2);
        return input;
    }

    @SuppressWarnings("unchecked")
    private static <R> R castReadValue(Object value) {
        return (R) value;
    }

    private static UnsupportedOperationException documentRoundTripUnsupported() {
        return new UnsupportedOperationException("Document schemas do not expose converterForAttribute");
    }

    /**
     * Supplies the schema that triggers one converter lookup.
     */
    enum TableSchemaType {
        BEAN {
            @Override
            void resolveObject() {
                TableSchema.fromBean(ObjectBean.class);
            }

            @Override
            void resolveUnsupported() {
                TableSchema.fromBean(UnsupportedBean.class);
            }

            @Override
            AttributeConverter<?> customProviderFirst() {
                return TableSchema.fromBean(CustomFirstBean.class).converterForAttribute("value");
            }

            @Override
            AttributeConverter<?> nullProviderThenDefault() {
                return TableSchema.fromBean(NullThenDefaultBean.class).converterForAttribute("value");
            }

            @Override
            void defaultProviderFirst() {
                TableSchema.fromBean(DefaultThenCustomBean.class);
            }

            @Override
            void throwingProvider() {
                TableSchema.fromBean(ThrowingThenDefaultBean.class);
            }

            @Override
            void resolveConcreteCollection() {
                TableSchema.fromBean(ArrayListBean.class);
            }

            @Override
            void resolveObjectListMember() {
                TableSchema.fromBean(ObjectListBean.class);
            }

            @Override
            AttributeConverter<?> customObjectConverter() {
                return TableSchema.fromBean(ObjectProviderBean.class).converterForAttribute("value");
            }

            @Override
            AttributeRoundTrip stringCollection() {
                CollectionRoundTripBean item = new CollectionRoundTripBean();
                item.setValue(stringSetInput());
                return roundTrip(TableSchema.fromBean(CollectionRoundTripBean.class),
                                 item,
                                 CollectionRoundTripBean::getValue);
            }

            @Override
            AttributeRoundTrip stringSet() {
                SetRoundTripBean item = new SetRoundTripBean();
                item.setValue(stringSetInput());
                return roundTrip(TableSchema.fromBean(SetRoundTripBean.class), item, SetRoundTripBean::getValue);
            }

            @Override
            AttributeRoundTrip stringIntegerMap() {
                MapRoundTripBean item = new MapRoundTripBean();
                item.setValue(stringIntegerMapInput());
                return roundTrip(TableSchema.fromBean(MapRoundTripBean.class), item, MapRoundTripBean::getValue);
            }

            @Override
            AttributeRoundTrip stringList() {
                ListRoundTripBean item = new ListRoundTripBean();
                item.setValue(stringListInput());
                return roundTrip(TableSchema.fromBean(ListRoundTripBean.class), item, ListRoundTripBean::getValue);
            }

            @Override
            AttributeRoundTrip enumValue() {
                EnumRoundTripBean item = new EnumRoundTripBean();
                item.setValue(RoundTripEnum.OPEN);
                return roundTrip(TableSchema.fromBean(EnumRoundTripBean.class), item, EnumRoundTripBean::getValue);
            }

            @Override
            AttributeRoundTrip nestedDocument() {
                NestedNameBean nested = new NestedNameBean();
                nested.setName("doc");
                NestedDocumentBean item = new NestedDocumentBean();
                item.setValue(nested);
                return roundTrip(TableSchema.fromBean(NestedDocumentBean.class),
                                 item,
                                 read -> read.getValue().getName());
            }
        },
        IMMUTABLE {
            @Override
            void resolveObject() {
                TableSchema.fromImmutableClass(ObjectModel.class);
            }

            @Override
            void resolveUnsupported() {
                TableSchema.fromImmutableClass(UnsupportedModel.class);
            }

            @Override
            AttributeConverter<?> customProviderFirst() {
                return TableSchema.fromImmutableClass(CustomFirstModel.class).converterForAttribute("value");
            }

            @Override
            AttributeConverter<?> nullProviderThenDefault() {
                return TableSchema.fromImmutableClass(NullThenDefaultModel.class).converterForAttribute("value");
            }

            @Override
            void defaultProviderFirst() {
                TableSchema.fromImmutableClass(DefaultThenCustomModel.class);
            }

            @Override
            void throwingProvider() {
                TableSchema.fromImmutableClass(ThrowingThenDefaultModel.class);
            }

            @Override
            void resolveConcreteCollection() {
                TableSchema.fromImmutableClass(ArrayListModel.class);
            }

            @Override
            void resolveObjectListMember() {
                TableSchema.fromImmutableClass(ObjectListModel.class);
            }

            @Override
            AttributeConverter<?> customObjectConverter() {
                return TableSchema.fromImmutableClass(ObjectProviderModel.class).converterForAttribute("value");
            }

            @Override
            AttributeRoundTrip stringCollection() {
                CollectionRoundTripModel item = new CollectionRoundTripModel.Builder().value(stringSetInput()).build();
                return roundTrip(TableSchema.fromImmutableClass(CollectionRoundTripModel.class),
                                 item,
                                 CollectionRoundTripModel::value);
            }

            @Override
            AttributeRoundTrip stringSet() {
                SetRoundTripModel item = new SetRoundTripModel.Builder().value(stringSetInput()).build();
                return roundTrip(TableSchema.fromImmutableClass(SetRoundTripModel.class),
                                 item,
                                 SetRoundTripModel::value);
            }

            @Override
            AttributeRoundTrip stringIntegerMap() {
                MapRoundTripModel item = new MapRoundTripModel.Builder().value(stringIntegerMapInput()).build();
                return roundTrip(TableSchema.fromImmutableClass(MapRoundTripModel.class),
                                 item,
                                 MapRoundTripModel::value);
            }

            @Override
            AttributeRoundTrip stringList() {
                ListRoundTripModel item = new ListRoundTripModel.Builder().value(stringListInput()).build();
                return roundTrip(TableSchema.fromImmutableClass(ListRoundTripModel.class),
                                 item,
                                 ListRoundTripModel::value);
            }

            @Override
            AttributeRoundTrip enumValue() {
                EnumRoundTripModel item = new EnumRoundTripModel.Builder().value(RoundTripEnum.OPEN).build();
                return roundTrip(TableSchema.fromImmutableClass(EnumRoundTripModel.class),
                                 item,
                                 EnumRoundTripModel::value);
            }

            @Override
            AttributeRoundTrip nestedDocument() {
                NestedNameModel nested = new NestedNameModel.Builder().name("doc").build();
                NestedDocumentModel item = new NestedDocumentModel.Builder().value(nested).build();
                return roundTrip(TableSchema.fromImmutableClass(NestedDocumentModel.class),
                                 item,
                                 read -> read.value().name());
            }
        },
        STATIC {
            @Override
            void resolveObject() {
                staticSchema(StaticObjectItem.class, StaticObjectItem::new, EnhancedType.of(Object.class),
                             StaticObjectItem::getValue, StaticObjectItem::setValue);
            }

            @Override
            void resolveUnsupported() {
                staticSchema(StaticUnsupportedItem.class, StaticUnsupportedItem::new,
                             EnhancedType.of(UnsupportedType.class),
                             StaticUnsupportedItem::getValue, StaticUnsupportedItem::setValue);
            }

            @Override
            AttributeConverter<?> customProviderFirst() {
                return staticSchema(StaticCustomItem.class, StaticCustomItem::new, EnhancedType.of(CustomType.class),
                                     StaticCustomItem::getValue, StaticCustomItem::setValue,
                                     new CustomTypeProvider(), DefaultAttributeConverterProvider.create())
                    .converterForAttribute("value");
            }

            @Override
            AttributeConverter<?> nullProviderThenDefault() {
                return staticSchema(StaticStringItem.class, StaticStringItem::new, EnhancedType.of(String.class),
                                     StaticStringItem::getValue, StaticStringItem::setValue,
                                     new ReturningNullProvider(), DefaultAttributeConverterProvider.create())
                    .converterForAttribute("value");
            }

            @Override
            void defaultProviderFirst() {
                staticSchema(StaticCustomItem.class, StaticCustomItem::new, EnhancedType.of(CustomType.class),
                             StaticCustomItem::getValue, StaticCustomItem::setValue,
                             DefaultAttributeConverterProvider.create(), new CustomTypeProvider());
            }

            @Override
            void throwingProvider() {
                staticSchema(StaticCustomItem.class, StaticCustomItem::new, EnhancedType.of(CustomType.class),
                             StaticCustomItem::getValue, StaticCustomItem::setValue,
                             new ThrowingProvider(), DefaultAttributeConverterProvider.create());
            }

            @Override
            void resolveConcreteCollection() {
                staticSchema(StaticArrayListItem.class, StaticArrayListItem::new,
                             new EnhancedType<ArrayList<String>>() { },
                             StaticArrayListItem::getValue, StaticArrayListItem::setValue);
            }

            @Override
            void resolveObjectListMember() {
                staticSchema(StaticObjectListItem.class, StaticObjectListItem::new,
                             EnhancedType.listOf(Object.class),
                             StaticObjectListItem::getValue, StaticObjectListItem::setValue);
            }

            @Override
            AttributeConverter<?> customObjectConverter() {
                return staticSchema(StaticObjectItem.class, StaticObjectItem::new, EnhancedType.of(Object.class),
                                     StaticObjectItem::getValue, StaticObjectItem::setValue,
                                     new ObjectProvider(), DefaultAttributeConverterProvider.create())
                    .converterForAttribute("value");
            }

            @Override
            AttributeRoundTrip stringCollection() {
                return staticRoundTrip(EnhancedType.collectionOf(String.class), stringSetInput());
            }

            @Override
            AttributeRoundTrip stringSet() {
                return staticRoundTrip(EnhancedType.setOf(String.class), stringSetInput());
            }

            @Override
            AttributeRoundTrip stringIntegerMap() {
                return staticRoundTrip(EnhancedType.mapOf(String.class, Integer.class), stringIntegerMapInput());
            }

            @Override
            AttributeRoundTrip stringList() {
                return staticRoundTrip(EnhancedType.listOf(String.class), stringListInput());
            }

            @Override
            AttributeRoundTrip enumValue() {
                return staticRoundTrip(EnhancedType.of(RoundTripEnum.class), RoundTripEnum.OPEN);
            }

            @Override
            AttributeRoundTrip nestedDocument() {
                return staticNestedDocument();
            }
        },
        STATIC_IMMUTABLE {
            @Override
            void resolveObject() {
                immutableSchema(ImmutableObjectItem.class, ImmutableObjectItem.Builder.class,
                                ImmutableObjectItem.Builder::new, ImmutableObjectItem.Builder::build,
                                EnhancedType.of(Object.class),
                                ImmutableObjectItem::value, ImmutableObjectItem.Builder::value);
            }

            @Override
            void resolveUnsupported() {
                immutableSchema(ImmutableUnsupportedItem.class, ImmutableUnsupportedItem.Builder.class,
                                ImmutableUnsupportedItem.Builder::new, ImmutableUnsupportedItem.Builder::build,
                                EnhancedType.of(UnsupportedType.class),
                                ImmutableUnsupportedItem::value, ImmutableUnsupportedItem.Builder::value);
            }

            @Override
            AttributeConverter<?> customProviderFirst() {
                return immutableSchema(ImmutableCustomItem.class, ImmutableCustomItem.Builder.class,
                                       ImmutableCustomItem.Builder::new, ImmutableCustomItem.Builder::build,
                                       EnhancedType.of(CustomType.class),
                                       ImmutableCustomItem::value, ImmutableCustomItem.Builder::value,
                                       new CustomTypeProvider(), DefaultAttributeConverterProvider.create())
                    .converterForAttribute("value");
            }

            @Override
            AttributeConverter<?> nullProviderThenDefault() {
                return immutableSchema(ImmutableStringItem.class, ImmutableStringItem.Builder.class,
                                       ImmutableStringItem.Builder::new, ImmutableStringItem.Builder::build,
                                       EnhancedType.of(String.class),
                                       ImmutableStringItem::value, ImmutableStringItem.Builder::value,
                                       new ReturningNullProvider(), DefaultAttributeConverterProvider.create())
                    .converterForAttribute("value");
            }

            @Override
            void defaultProviderFirst() {
                immutableSchema(ImmutableCustomItem.class, ImmutableCustomItem.Builder.class,
                                ImmutableCustomItem.Builder::new, ImmutableCustomItem.Builder::build,
                                EnhancedType.of(CustomType.class),
                                ImmutableCustomItem::value, ImmutableCustomItem.Builder::value,
                                DefaultAttributeConverterProvider.create(), new CustomTypeProvider());
            }

            @Override
            void throwingProvider() {
                immutableSchema(ImmutableCustomItem.class, ImmutableCustomItem.Builder.class,
                                ImmutableCustomItem.Builder::new, ImmutableCustomItem.Builder::build,
                                EnhancedType.of(CustomType.class),
                                ImmutableCustomItem::value, ImmutableCustomItem.Builder::value,
                                new ThrowingProvider(), DefaultAttributeConverterProvider.create());
            }

            @Override
            void resolveConcreteCollection() {
                immutableSchema(ImmutableArrayListItem.class, ImmutableArrayListItem.Builder.class,
                                ImmutableArrayListItem.Builder::new, ImmutableArrayListItem.Builder::build,
                                new EnhancedType<ArrayList<String>>() { },
                                ImmutableArrayListItem::value, ImmutableArrayListItem.Builder::value);
            }

            @Override
            void resolveObjectListMember() {
                immutableSchema(ImmutableObjectListItem.class, ImmutableObjectListItem.Builder.class,
                                ImmutableObjectListItem.Builder::new, ImmutableObjectListItem.Builder::build,
                                EnhancedType.listOf(Object.class),
                                ImmutableObjectListItem::value, ImmutableObjectListItem.Builder::value);
            }

            @Override
            AttributeConverter<?> customObjectConverter() {
                return immutableSchema(ImmutableObjectItem.class, ImmutableObjectItem.Builder.class,
                                       ImmutableObjectItem.Builder::new, ImmutableObjectItem.Builder::build,
                                       EnhancedType.of(Object.class),
                                       ImmutableObjectItem::value, ImmutableObjectItem.Builder::value,
                                       new ObjectProvider(), DefaultAttributeConverterProvider.create())
                    .converterForAttribute("value");
            }

            @Override
            AttributeRoundTrip stringCollection() {
                return immutableRoundTrip(EnhancedType.collectionOf(String.class), stringSetInput());
            }

            @Override
            AttributeRoundTrip stringSet() {
                return immutableRoundTrip(EnhancedType.setOf(String.class), stringSetInput());
            }

            @Override
            AttributeRoundTrip stringIntegerMap() {
                return immutableRoundTrip(EnhancedType.mapOf(String.class, Integer.class), stringIntegerMapInput());
            }

            @Override
            AttributeRoundTrip stringList() {
                return immutableRoundTrip(EnhancedType.listOf(String.class), stringListInput());
            }

            @Override
            AttributeRoundTrip enumValue() {
                return immutableRoundTrip(EnhancedType.of(RoundTripEnum.class), RoundTripEnum.OPEN);
            }

            @Override
            AttributeRoundTrip nestedDocument() {
                return immutableNestedDocument();
            }
        },
        DOCUMENT {
            @Override
            void resolveObject() {
                convertDocument(EnhancedType.of(Object.class), new Object());
            }

            @Override
            void resolveUnsupported() {
                convertDocument(EnhancedType.of(UnsupportedType.class), new UnsupportedType());
            }

            @Override
            AttributeConverter<?> customProviderFirst() {
                CustomTypeProvider provider = new CustomTypeProvider();
                convertDocument(EnhancedType.of(CustomType.class),
                                new CustomType("x"),
                                provider,
                                AttributeConverterProvider.defaultProvider());
                return provider.converter();
            }

            @Override
            AttributeConverter<?> nullProviderThenDefault() {
                convertDocument(EnhancedType.of(String.class),
                                "text",
                                new ReturningNullProvider(),
                                AttributeConverterProvider.defaultProvider());
                return AttributeConverterProvider.defaultProvider().converterFor(EnhancedType.of(String.class));
            }

            @Override
            void defaultProviderFirst() {
                convertDocument(EnhancedType.of(CustomType.class),
                                new CustomType(),
                                AttributeConverterProvider.defaultProvider(),
                                new CustomTypeProvider());
            }

            @Override
            void throwingProvider() {
                convertDocument(EnhancedType.of(CustomType.class),
                                new CustomType(),
                                new ThrowingProvider(),
                                AttributeConverterProvider.defaultProvider());
            }

            @Override
            void resolveConcreteCollection() {
                convertDocument(new EnhancedType<ArrayList<String>>() { }, new ArrayList<String>());
            }

            @Override
            void resolveObjectListMember() {
                convertDocument(EnhancedType.listOf(Object.class), new ArrayList<Object>());
            }

            @Override
            AttributeConverter<?> customObjectConverter() {
                ObjectProvider provider = new ObjectProvider();
                convertDocument(EnhancedType.of(Object.class),
                                "x",
                                provider,
                                AttributeConverterProvider.defaultProvider());
                return provider.converter();
            }
        };

        abstract void resolveObject();

        abstract void resolveUnsupported();

        abstract AttributeConverter<?> customProviderFirst();

        abstract AttributeConverter<?> nullProviderThenDefault();

        abstract void defaultProviderFirst();

        abstract void throwingProvider();

        abstract void resolveConcreteCollection();

        abstract void resolveObjectListMember();

        abstract AttributeConverter<?> customObjectConverter();

        AttributeRoundTrip stringCollection() {
            throw documentRoundTripUnsupported();
        }

        AttributeRoundTrip stringSet() {
            throw documentRoundTripUnsupported();
        }

        AttributeRoundTrip stringIntegerMap() {
            throw documentRoundTripUnsupported();
        }

        AttributeRoundTrip stringList() {
            throw documentRoundTripUnsupported();
        }

        AttributeRoundTrip enumValue() {
            throw documentRoundTripUnsupported();
        }

        AttributeRoundTrip nestedDocument() {
            throw documentRoundTripUnsupported();
        }
    }

    private static final class AttributeRoundTrip {
        private final AttributeConverter<?> converter;
        private final AttributeValue stored;
        private final Object readValue;

        private AttributeRoundTrip(AttributeConverter<?> converter, AttributeValue stored, Object readValue) {
            this.converter = converter;
            this.stored = stored;
            this.readValue = readValue;
        }

        private AttributeConverter<?> converter() {
            return converter;
        }

        private AttributeValue stored() {
            return stored;
        }

        private Object readValue() {
            return readValue;
        }
    }

    private static final class StaticObjectItem {
        private Object value;

        private StaticObjectItem() {
        }

        private Object getValue() {
            return value;
        }

        private void setValue(Object value) {
            this.value = value;
        }
    }

    private static final class StaticUnsupportedItem {
        private UnsupportedType value;

        private StaticUnsupportedItem() {
        }

        private UnsupportedType getValue() {
            return value;
        }

        private void setValue(UnsupportedType value) {
            this.value = value;
        }
    }

    private static final class StaticCustomItem {
        private CustomType value;

        private StaticCustomItem() {
        }

        private CustomType getValue() {
            return value;
        }

        private void setValue(CustomType value) {
            this.value = value;
        }
    }

    private static final class StaticStringItem {
        private String value;

        private StaticStringItem() {
        }

        private String getValue() {
            return value;
        }

        private void setValue(String value) {
            this.value = value;
        }
    }

    private static final class StaticArrayListItem {
        private ArrayList<String> value;

        private StaticArrayListItem() {
        }

        private ArrayList<String> getValue() {
            return value;
        }

        private void setValue(ArrayList<String> value) {
            this.value = value;
        }
    }

    private static final class StaticObjectListItem {
        private List<Object> value;

        private StaticObjectListItem() {
        }

        private List<Object> getValue() {
            return value;
        }

        private void setValue(List<Object> value) {
            this.value = value;
        }
    }

    private static final class ImmutableObjectItem {
        private final Object value;

        private ImmutableObjectItem(Builder builder) {
            this.value = builder.value;
        }

        private Object value() {
            return value;
        }

        private static final class Builder {
            private Object value;

            private Builder() {
            }

            private Builder value(Object value) {
                this.value = value;
                return this;
            }

            private ImmutableObjectItem build() {
                return new ImmutableObjectItem(this);
            }
        }
    }

    private static final class ImmutableUnsupportedItem {
        private final UnsupportedType value;

        private ImmutableUnsupportedItem(Builder builder) {
            this.value = builder.value;
        }

        private UnsupportedType value() {
            return value;
        }

        private static final class Builder {
            private UnsupportedType value;

            private Builder() {
            }

            private Builder value(UnsupportedType value) {
                this.value = value;
                return this;
            }

            private ImmutableUnsupportedItem build() {
                return new ImmutableUnsupportedItem(this);
            }
        }
    }

    private static final class ImmutableCustomItem {
        private final CustomType value;

        private ImmutableCustomItem(Builder builder) {
            this.value = builder.value;
        }

        private CustomType value() {
            return value;
        }

        private static final class Builder {
            private CustomType value;

            private Builder() {
            }

            private Builder value(CustomType value) {
                this.value = value;
                return this;
            }

            private ImmutableCustomItem build() {
                return new ImmutableCustomItem(this);
            }
        }
    }

    private static final class ImmutableStringItem {
        private final String value;

        private ImmutableStringItem(Builder builder) {
            this.value = builder.value;
        }

        private String value() {
            return value;
        }

        private static final class Builder {
            private String value;

            private Builder() {
            }

            private Builder value(String value) {
                this.value = value;
                return this;
            }

            private ImmutableStringItem build() {
                return new ImmutableStringItem(this);
            }
        }
    }

    private static final class ImmutableArrayListItem {
        private final ArrayList<String> value;

        private ImmutableArrayListItem(Builder builder) {
            this.value = builder.value;
        }

        private ArrayList<String> value() {
            return value;
        }

        private static final class Builder {
            private ArrayList<String> value;

            private Builder() {
            }

            private Builder value(ArrayList<String> value) {
                this.value = value;
                return this;
            }

            private ImmutableArrayListItem build() {
                return new ImmutableArrayListItem(this);
            }
        }
    }

    private static final class ImmutableObjectListItem {
        private final List<Object> value;

        private ImmutableObjectListItem(Builder builder) {
            this.value = builder.value;
        }

        private List<Object> value() {
            return value;
        }

        private static final class Builder {
            private List<Object> value;

            private Builder() {
            }

            private Builder value(List<Object> value) {
                this.value = value;
                return this;
            }

            private ImmutableObjectListItem build() {
                return new ImmutableObjectListItem(this);
            }
        }
    }

    @DynamoDbBean
    public static class ObjectBean {
        private Object value;

        public Object getValue() {
            return value;
        }

        public void setValue(Object value) {
            this.value = value;
        }
    }

    @DynamoDbBean
    public static class UnsupportedBean {
        private UnsupportedType value;

        public UnsupportedType getValue() {
            return value;
        }

        public void setValue(UnsupportedType value) {
            this.value = value;
        }
    }

    @DynamoDbBean(converterProviders = {
        CustomTypeProvider.class,
        DefaultAttributeConverterProvider.class
    })
    public static class CustomFirstBean {
        private CustomType value;

        public CustomType getValue() {
            return value;
        }

        public void setValue(CustomType value) {
            this.value = value;
        }
    }

    @DynamoDbBean(converterProviders = {
        ReturningNullProvider.class,
        DefaultAttributeConverterProvider.class
    })
    public static class NullThenDefaultBean {
        private String value;

        public String getValue() {
            return value;
        }

        public void setValue(String value) {
            this.value = value;
        }
    }

    @DynamoDbBean(converterProviders = {
        DefaultAttributeConverterProvider.class,
        CustomTypeProvider.class
    })
    public static class DefaultThenCustomBean {
        private CustomType value;

        public CustomType getValue() {
            return value;
        }

        public void setValue(CustomType value) {
            this.value = value;
        }
    }

    @DynamoDbBean(converterProviders = {
        ThrowingProvider.class,
        DefaultAttributeConverterProvider.class
    })
    public static class ThrowingThenDefaultBean {
        private CustomType value;

        public CustomType getValue() {
            return value;
        }

        public void setValue(CustomType value) {
            this.value = value;
        }
    }

    @DynamoDbBean
    public static class ArrayListBean {
        private ArrayList<String> value;

        public ArrayList<String> getValue() {
            return value;
        }

        public void setValue(ArrayList<String> value) {
            this.value = value;
        }
    }

    @DynamoDbBean
    public static class ObjectListBean {
        private List<Object> value;

        public List<Object> getValue() {
            return value;
        }

        public void setValue(List<Object> value) {
            this.value = value;
        }
    }

    @DynamoDbBean(converterProviders = {
        ObjectProvider.class,
        DefaultAttributeConverterProvider.class
    })
    public static class ObjectProviderBean {
        private Object value;

        public Object getValue() {
            return value;
        }

        public void setValue(Object value) {
            this.value = value;
        }
    }

    @DynamoDbImmutable(builder = ObjectModel.Builder.class)
    public static final class ObjectModel {
        private final Object value;

        private ObjectModel(Builder builder) {
            this.value = builder.value;
        }

        public Object value() {
            return value;
        }

        public static final class Builder {
            private Object value;

            public Builder value(Object value) {
                this.value = value;
                return this;
            }

            public ObjectModel build() {
                return new ObjectModel(this);
            }
        }
    }

    @DynamoDbImmutable(builder = UnsupportedModel.Builder.class)
    public static final class UnsupportedModel {
        private final UnsupportedType value;

        private UnsupportedModel(Builder builder) {
            this.value = builder.value;
        }

        public UnsupportedType value() {
            return value;
        }

        public static final class Builder {
            private UnsupportedType value;

            public Builder value(UnsupportedType value) {
                this.value = value;
                return this;
            }

            public UnsupportedModel build() {
                return new UnsupportedModel(this);
            }
        }
    }

    @DynamoDbImmutable(builder = CustomFirstModel.Builder.class, converterProviders = {
        CustomTypeProvider.class,
        DefaultAttributeConverterProvider.class
    })
    public static final class CustomFirstModel {
        private final CustomType value;

        private CustomFirstModel(Builder builder) {
            this.value = builder.value;
        }

        public CustomType value() {
            return value;
        }

        public static final class Builder {
            private CustomType value;

            public Builder value(CustomType value) {
                this.value = value;
                return this;
            }

            public CustomFirstModel build() {
                return new CustomFirstModel(this);
            }
        }
    }

    @DynamoDbImmutable(builder = NullThenDefaultModel.Builder.class, converterProviders = {
        ReturningNullProvider.class,
        DefaultAttributeConverterProvider.class
    })
    public static final class NullThenDefaultModel {
        private final String value;

        private NullThenDefaultModel(Builder builder) {
            this.value = builder.value;
        }

        public String value() {
            return value;
        }

        public static final class Builder {
            private String value;

            public Builder value(String value) {
                this.value = value;
                return this;
            }

            public NullThenDefaultModel build() {
                return new NullThenDefaultModel(this);
            }
        }
    }

    @DynamoDbImmutable(builder = DefaultThenCustomModel.Builder.class, converterProviders = {
        DefaultAttributeConverterProvider.class,
        CustomTypeProvider.class
    })
    public static final class DefaultThenCustomModel {
        private final CustomType value;

        private DefaultThenCustomModel(Builder builder) {
            this.value = builder.value;
        }

        public CustomType value() {
            return value;
        }

        public static final class Builder {
            private CustomType value;

            public Builder value(CustomType value) {
                this.value = value;
                return this;
            }

            public DefaultThenCustomModel build() {
                return new DefaultThenCustomModel(this);
            }
        }
    }

    @DynamoDbImmutable(builder = ThrowingThenDefaultModel.Builder.class, converterProviders = {
        ThrowingProvider.class,
        DefaultAttributeConverterProvider.class
    })
    public static final class ThrowingThenDefaultModel {
        private final CustomType value;

        private ThrowingThenDefaultModel(Builder builder) {
            this.value = builder.value;
        }

        public CustomType value() {
            return value;
        }

        public static final class Builder {
            private CustomType value;

            public Builder value(CustomType value) {
                this.value = value;
                return this;
            }

            public ThrowingThenDefaultModel build() {
                return new ThrowingThenDefaultModel(this);
            }
        }
    }

    @DynamoDbImmutable(builder = ArrayListModel.Builder.class)
    public static final class ArrayListModel {
        private final ArrayList<String> value;

        private ArrayListModel(Builder builder) {
            this.value = builder.value;
        }

        public ArrayList<String> value() {
            return value;
        }

        public static final class Builder {
            private ArrayList<String> value;

            public Builder value(ArrayList<String> value) {
                this.value = value;
                return this;
            }

            public ArrayListModel build() {
                return new ArrayListModel(this);
            }
        }
    }

    @DynamoDbImmutable(builder = ObjectListModel.Builder.class)
    public static final class ObjectListModel {
        private final List<Object> value;

        private ObjectListModel(Builder builder) {
            this.value = builder.value;
        }

        public List<Object> value() {
            return value;
        }

        public static final class Builder {
            private List<Object> value;

            public Builder value(List<Object> value) {
                this.value = value;
                return this;
            }

            public ObjectListModel build() {
                return new ObjectListModel(this);
            }
        }
    }

    @DynamoDbImmutable(builder = ObjectProviderModel.Builder.class, converterProviders = {
        ObjectProvider.class,
        DefaultAttributeConverterProvider.class
    })
    public static final class ObjectProviderModel {
        private final Object value;

        private ObjectProviderModel(Builder builder) {
            this.value = builder.value;
        }

        public Object value() {
            return value;
        }

        public static final class Builder {
            private Object value;

            public Builder value(Object value) {
                this.value = value;
                return this;
            }

            public ObjectProviderModel build() {
                return new ObjectProviderModel(this);
            }
        }
    }

    @DynamoDbBean
    public static class CollectionRoundTripBean {
        private Collection<String> value;

        public Collection<String> getValue() {
            return value;
        }

        public void setValue(Collection<String> value) {
            this.value = value;
        }
    }

    @DynamoDbBean
    public static class SetRoundTripBean {
        private Set<String> value;

        public Set<String> getValue() {
            return value;
        }

        public void setValue(Set<String> value) {
            this.value = value;
        }
    }

    @DynamoDbBean
    public static class MapRoundTripBean {
        private Map<String, Integer> value;

        public Map<String, Integer> getValue() {
            return value;
        }

        public void setValue(Map<String, Integer> value) {
            this.value = value;
        }
    }

    @DynamoDbBean
    public static class ListRoundTripBean {
        private List<String> value;

        public List<String> getValue() {
            return value;
        }

        public void setValue(List<String> value) {
            this.value = value;
        }
    }

    @DynamoDbBean
    public static class EnumRoundTripBean {
        private RoundTripEnum value;

        public RoundTripEnum getValue() {
            return value;
        }

        public void setValue(RoundTripEnum value) {
            this.value = value;
        }
    }

    @DynamoDbBean
    public static class NestedNameBean {
        private String name;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }
    }

    @DynamoDbBean
    public static class NestedDocumentBean {
        private NestedNameBean value;

        public NestedNameBean getValue() {
            return value;
        }

        public void setValue(NestedNameBean value) {
            this.value = value;
        }
    }

    @DynamoDbImmutable(builder = CollectionRoundTripModel.Builder.class)
    public static final class CollectionRoundTripModel {
        private final Collection<String> value;

        private CollectionRoundTripModel(Builder builder) {
            this.value = builder.value;
        }

        public Collection<String> value() {
            return value;
        }

        public static final class Builder {
            private Collection<String> value;

            public Builder value(Collection<String> value) {
                this.value = value;
                return this;
            }

            public CollectionRoundTripModel build() {
                return new CollectionRoundTripModel(this);
            }
        }
    }

    @DynamoDbImmutable(builder = SetRoundTripModel.Builder.class)
    public static final class SetRoundTripModel {
        private final Set<String> value;

        private SetRoundTripModel(Builder builder) {
            this.value = builder.value;
        }

        public Set<String> value() {
            return value;
        }

        public static final class Builder {
            private Set<String> value;

            public Builder value(Set<String> value) {
                this.value = value;
                return this;
            }

            public SetRoundTripModel build() {
                return new SetRoundTripModel(this);
            }
        }
    }

    @DynamoDbImmutable(builder = MapRoundTripModel.Builder.class)
    public static final class MapRoundTripModel {
        private final Map<String, Integer> value;

        private MapRoundTripModel(Builder builder) {
            this.value = builder.value;
        }

        public Map<String, Integer> value() {
            return value;
        }

        public static final class Builder {
            private Map<String, Integer> value;

            public Builder value(Map<String, Integer> value) {
                this.value = value;
                return this;
            }

            public MapRoundTripModel build() {
                return new MapRoundTripModel(this);
            }
        }
    }

    @DynamoDbImmutable(builder = ListRoundTripModel.Builder.class)
    public static final class ListRoundTripModel {
        private final List<String> value;

        private ListRoundTripModel(Builder builder) {
            this.value = builder.value;
        }

        public List<String> value() {
            return value;
        }

        public static final class Builder {
            private List<String> value;

            public Builder value(List<String> value) {
                this.value = value;
                return this;
            }

            public ListRoundTripModel build() {
                return new ListRoundTripModel(this);
            }
        }
    }

    @DynamoDbImmutable(builder = EnumRoundTripModel.Builder.class)
    public static final class EnumRoundTripModel {
        private final RoundTripEnum value;

        private EnumRoundTripModel(Builder builder) {
            this.value = builder.value;
        }

        public RoundTripEnum value() {
            return value;
        }

        public static final class Builder {
            private RoundTripEnum value;

            public Builder value(RoundTripEnum value) {
                this.value = value;
                return this;
            }

            public EnumRoundTripModel build() {
                return new EnumRoundTripModel(this);
            }
        }
    }

    @DynamoDbImmutable(builder = NestedNameModel.Builder.class)
    public static final class NestedNameModel {
        private final String name;

        private NestedNameModel(Builder builder) {
            this.name = builder.name;
        }

        public String name() {
            return name;
        }

        public static final class Builder {
            private String name;

            public Builder name(String name) {
                this.name = name;
                return this;
            }

            public NestedNameModel build() {
                return new NestedNameModel(this);
            }
        }
    }

    @DynamoDbImmutable(builder = NestedDocumentModel.Builder.class)
    public static final class NestedDocumentModel {
        private final NestedNameModel value;

        private NestedDocumentModel(Builder builder) {
            this.value = builder.value;
        }

        public NestedNameModel value() {
            return value;
        }

        public static final class Builder {
            private NestedNameModel value;

            public Builder value(NestedNameModel value) {
                this.value = value;
                return this;
            }

            public NestedDocumentModel build() {
                return new NestedDocumentModel(this);
            }
        }
    }

    public enum RoundTripEnum {
        OPEN,
        CLOSED
    }

    public static final class CustomType {
        private final String value;

        public CustomType() {
            this(null);
        }

        public CustomType(String value) {
            this.value = value;
        }

        public String value() {
            return value;
        }
    }

    public static final class CustomTypeConverter implements AttributeConverter<CustomType> {
        @Override
        public AttributeValue transformFrom(CustomType input) {
            return AttributeValue.fromS("custom:" + input.value());
        }

        @Override
        public CustomType transformTo(AttributeValue input) {
            String stored = input.s();
            String value = stored != null && stored.startsWith("custom:")
                           ? stored.substring("custom:".length())
                           : stored;
            return new CustomType(value);
        }

        @Override
        public EnhancedType<CustomType> type() {
            return EnhancedType.of(CustomType.class);
        }

        @Override
        public AttributeValueType attributeValueType() {
            return AttributeValueType.S;
        }
    }

    public static class CustomTypeProvider implements AttributeConverterProvider {
        private final CustomTypeConverter converter = new CustomTypeConverter();

        @Override
        @SuppressWarnings("unchecked")
        public <T> AttributeConverter<T> converterFor(EnhancedType<T> enhancedType) {
            if (EnhancedType.of(CustomType.class).equals(enhancedType)) {
                return (AttributeConverter<T>) converter;
            }
            return null;
        }

        private CustomTypeConverter converter() {
            return converter;
        }
    }
}
