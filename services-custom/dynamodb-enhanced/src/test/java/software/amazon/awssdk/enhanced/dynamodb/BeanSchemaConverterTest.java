package software.amazon.awssdk.enhanced.dynamodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.DocumentAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.ListAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.MapAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.SetAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.StringAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.mapper.BeanTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.mapper.BeanTableSchemaParams;
import software.amazon.awssdk.enhanced.dynamodb.mapper.ImmutableTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbConvertedBy;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Tests converter selection and item conversion for bean based table schemas.
 * <p>
 * The tests cover scalar, enumeration, collection, map, and nested bean attributes. They also verify null handling,
 * schema caching, declared converter providers, and attribute converters during schema creation and item conversion.
 */
public class BeanSchemaConverterTest {

    @BeforeEach
    void setUp() {
        clearSchemaCache(BeanTableSchema.class);
        clearSchemaCache(ImmutableTableSchema.class);
        ObjectProvider.reset();
        UnsupportedTypeOnlyProvider.reset();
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

    private static <T> TableSchema<T> beanSchema(Class<T> beanClass) {
        BeanTableSchemaParams<T> params = BeanTableSchemaParams.builder(beanClass)
                                          .lookup(MethodHandles.lookup())
                                          .build();
        return TableSchema.fromBean(params);
    }

    @Test
    @DisplayName("A nonnull string property selects StringAttributeConverter and round-trips")
    void fromBean_whenNonnullString_selectsStringConverterAndRoundTrips() {
        TableSchema<StringBean> schema = TableSchema.fromBean(StringBean.class);
        StringBean model = new StringBean();
        model.setId("id-1");
        model.setValue("hello");

        Map<String, AttributeValue> map = schema.itemToMap(model, true);
        StringBean read = schema.mapToItem(map);

        AttributeConverter<?> converter = schema.converterForAttribute("value");
        assertThat(converter).isInstanceOf(StringAttributeConverter.class);
        assertThat(converter.attributeValueType()).isEqualTo(AttributeValueType.S);
        assertThat(map.get("value").s()).isEqualTo("hello");
        assertThat(read.getValue()).isEqualTo("hello");
    }

    @Test
    @DisplayName("A string list with a duplicate is stored as L and read as an ArrayList")
    void fromBean_whenStringListWithDuplicate_preservesOrderAndDuplicateAsArrayList() {
        TableSchema<StringListBean> schema = beanSchema(StringListBean.class);
        StringListBean model = new StringListBean();
        model.setId("id-1");
        List<String> input = new ArrayList<>();
        input.add("a");
        input.add("b");
        input.add("a");
        model.setValue(input);

        Map<String, AttributeValue> map = schema.itemToMap(model, true);
        StringListBean read = schema.mapToItem(map);

        AttributeConverter<?> converter = schema.converterForAttribute("value");
        assertThat(converter).isInstanceOf(ListAttributeConverter.class);
        assertThat(converter.attributeValueType()).isEqualTo(AttributeValueType.L);
        assertThat(read.getValue()).isInstanceOf(ArrayList.class)
                                   .containsExactly("a", "b", "a");
    }

    @Test
    @DisplayName("A nested bean property selects DocumentAttributeConverter and is reconstructed")
    void fromBean_whenNestedBean_selectsDocumentConverterAndReconstructsNestedValue() {
        TableSchema<NestedOuterBean> schema = beanSchema(NestedOuterBean.class);
        NestedInnerBean nested = new NestedInnerBean();
        nested.setNestedValue("inner");
        NestedOuterBean model = new NestedOuterBean();
        model.setId("id-1");
        model.setValue(nested);

        Map<String, AttributeValue> map = schema.itemToMap(model, true);
        NestedOuterBean read = schema.mapToItem(map);

        AttributeConverter<?> converter = schema.converterForAttribute("value");
        assertThat(converter).isInstanceOf(DocumentAttributeConverter.class);
        assertThat(converter.attributeValueType()).isEqualTo(AttributeValueType.M);
        assertThat(read.getValue().getNestedValue()).isEqualTo("inner");
    }

    @Test
    @DisplayName("itemToMap with ignoreNulls false stores a null string as DynamoDB NULL")
    void itemToMap_whenNullStringIgnoreNullsFalse_includesNulValue() {
        TableSchema<StringBean> schema = TableSchema.fromBean(StringBean.class);
        StringBean model = new StringBean();
        model.setId("id-1");

        Map<String, AttributeValue> map = schema.itemToMap(model, false);

        assertThat(map).containsEntry("value", AttributeValue.fromNul(true));
    }

    @Test
    @DisplayName("itemToMap with ignoreNulls true omits a null string property")
    void itemToMap_whenNullStringIgnoreNullsTrue_omitsValue() {
        TableSchema<StringBean> schema = TableSchema.fromBean(StringBean.class);
        StringBean model = new StringBean();
        model.setId("id-1");

        Map<String, AttributeValue> map = schema.itemToMap(model, true);

        assertThat(map).doesNotContainKey("value");
    }

    @Test
    @DisplayName("mapToItem skips the setter for a DynamoDB NULL string property")
    void mapToItem_whenNulString_doesNotCallSetterAndLeavesValueNull() {
        TableSchema<NullReadBean> schema = beanSchema(NullReadBean.class);
        Map<String, AttributeValue> map = new HashMap<>();
        map.put("id", AttributeValue.fromS("id-1"));
        map.put("value", AttributeValue.fromNul(true));

        NullReadBean read = schema.mapToItem(map);

        assertThat(read).isNotNull();
        assertThat(read.valueSetterCalls).isZero();
        assertThat(read.getValue()).isNull();
    }

    @Test
    @DisplayName("Bean schema factory caches by model class")
    void fromBean_whenSameClassTwice_returnsSameBeanTableSchemaReference() {
        BeanTableSchema<StringBean> first = TableSchema.fromBean(StringBean.class);
        BeanTableSchema<StringBean> second = TableSchema.fromBean(StringBean.class);

        assertThat(first).isSameAs(second);
        assertThat(first).isInstanceOf(BeanTableSchema.class);
    }

    @Test
    @DisplayName("Generic schema factory dispatches a bean class")
    void fromClass_whenBeanModel_returnsBeanTableSchemaWithStringConverter() {
        StringBean item = new StringBean();
        item.setId("id-1");
        item.setValue("text");

        TableSchema<StringBean> schema = TableSchema.fromClass(StringBean.class);
        Map<String, AttributeValue> map = schema.itemToMap(item, true);

        assertThat(schema).isInstanceOf(BeanTableSchema.class);
        assertThat(schema.converterForAttribute("value")).isInstanceOf(StringAttributeConverter.class);
        assertThat(map.get("value").s()).isEqualTo("text");
    }

    @Test
    @DisplayName("ConvertedBy intercepts Object and does not consult the schema provider for that type")
    void fromBean_whenObjectConvertedBy_selectsObjectStringConverterAndSkipsProvider() {
        TableSchema<ConvertedObjectBean> schema = beanSchema(ConvertedObjectBean.class);
        ConvertedObjectBean model = new ConvertedObjectBean();
        model.setValue(new Object());

        Map<String, AttributeValue> map = schema.itemToMap(model, true);
        ConvertedObjectBean read = schema.mapToItem(map);

        AttributeConverter<?> converter = schema.converterForAttribute("value");
        assertThat(converter).isInstanceOf(ObjectStringConverter.class);
        assertThat(converter.attributeValueType()).isEqualTo(AttributeValueType.S);
        assertThat(ObjectProvider.current().requestedTypes()).doesNotContain(EnhancedType.of(Object.class));
        assertThat(read.getValue()).isEqualTo("custom");
    }

    @Test
    @DisplayName("ConvertedBy intercepts UnsupportedType with UnsupportedStringConverter")
    void fromBean_whenUnsupportedConvertedBy_selectsUnsupportedStringConverterAndRoundTrips() {
        TableSchema<ConvertedUnsupportedBean> schema = beanSchema(ConvertedUnsupportedBean.class);
        ConvertedUnsupportedBean model = new ConvertedUnsupportedBean();
        UnsupportedType input = new UnsupportedType();
        model.setValue(input);

        Map<String, AttributeValue> map = schema.itemToMap(model, true);
        ConvertedUnsupportedBean read = schema.mapToItem(map);

        AttributeConverter<?> converter = schema.converterForAttribute("value");
        assertThat(converter).isInstanceOf(UnsupportedStringConverter.class);
        assertThat(converter.attributeValueType()).isEqualTo(AttributeValueType.S);
        assertThat(read.getValue()).isEqualTo(input);
    }

    @Test
    @DisplayName("ConvertedBy intercepts ArrayList and the setter receives an ArrayList")
    void fromBean_whenArrayListConvertedBy_selectsArrayListConverterAndSetterReceivesArrayList() {
        TableSchema<ConvertedArrayListBean> schema = beanSchema(ConvertedArrayListBean.class);
        ConvertedArrayListBean model = new ConvertedArrayListBean();
        ArrayList<String> input = new ArrayList<>();
        input.add("a");
        input.add("b");
        model.setValue(input);

        Map<String, AttributeValue> map = schema.itemToMap(model, true);
        ConvertedArrayListBean read = schema.mapToItem(map);

        AttributeConverter<?> converter = schema.converterForAttribute("value");
        assertThat(converter).isInstanceOf(ArrayListConverter.class);
        assertThat(converter.attributeValueType()).isEqualTo(AttributeValueType.L);
        assertThat(map.get("value").hasL()).isTrue();
        assertThat(read.getValue()).isInstanceOf(ArrayList.class)
                                   .containsExactly("a", "b");
    }

    @Test
    @DisplayName("An empty provider list fails with NPE when no attribute converter is present")
    void fromBean_whenEmptyProvidersWithoutConvertedBy_throwsNullPointerException() {
        assertThatThrownBy(() -> beanSchema(EmptyProvidersBean.class))
            .isInstanceOf(NullPointerException.class)
            .satisfies(ex -> assertThat(ex.getMessage() == null || ex.getMessage().contains("null")).isTrue());
    }

    @Test
    @DisplayName("ConvertedBy still works when the bean declares an empty provider list")
    void fromBean_whenEmptyProvidersWithConvertedBy_usesCustomStringConverter() {
        TableSchema<EmptyProvidersConvertedBean> schema =
            beanSchema(EmptyProvidersConvertedBean.class);
        EmptyProvidersConvertedBean model = new EmptyProvidersConvertedBean();
        model.setValue("text");

        Map<String, AttributeValue> map = schema.itemToMap(model, true);
        EmptyProvidersConvertedBean read = schema.mapToItem(map);

        AttributeConverter<?> converter = schema.converterForAttribute("value");
        assertThat(converter).isInstanceOf(CustomStringConverter.class);
        assertThat(converter.attributeValueType()).isEqualTo(AttributeValueType.S);
        assertThat(map.get("value").s()).isEqualTo("custom:text");
        assertThat(read.getValue()).isEqualTo("text");
    }

    @Test
    @DisplayName("A custom provider is not consulted for list members during default fallback")
    void fromBean_whenUnsupportedListWithCustomMemberProvider_throwsForMemberType() {

        assertThatThrownBy(() -> beanSchema(UnsupportedListBean.class))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(String.valueOf(EnhancedType.of(UnsupportedType.class)));
        assertThat(UnsupportedTypeOnlyProvider.current().requestedTypes()).hasSize(1);
        EnhancedType<?> requestedType = UnsupportedTypeOnlyProvider.current().requestedTypes().get(0);
        assertThat(requestedType.rawClass()).isEqualTo(List.class);
        assertThat(requestedType.rawClassParameters()).containsExactly(EnhancedType.of(UnsupportedType.class));
    }

    @Test
    @DisplayName("A Collection of String is stored as SS and read as a LinkedHashSet")
    void fromBean_whenStringCollection_selectsSetConverterAndReadsLinkedHashSet() {
        TableSchema<StringCollectionBean> schema = beanSchema(StringCollectionBean.class);
        StringCollectionBean model = new StringCollectionBean();
        Collection<String> input = new LinkedHashSet<>();
        input.add("a");
        input.add("b");
        model.setValue(input);

        Map<String, AttributeValue> map = schema.itemToMap(model, true);
        StringCollectionBean read = schema.mapToItem(map);

        AttributeConverter<?> converter = schema.converterForAttribute("value");
        assertThat(converter).isInstanceOf(SetAttributeConverter.class);
        assertThat(converter.attributeValueType()).isEqualTo(AttributeValueType.SS);
        assertThat(read.getValue()).isInstanceOf(LinkedHashSet.class)
                                   .containsExactly("a", "b");
    }

    @Test
    @DisplayName("A string set is stored as SS and read as a LinkedHashSet")
    void fromBean_whenStringSet_selectsSetConverterAndReadsLinkedHashSet() {
        TableSchema<StringSetBean> schema = beanSchema(StringSetBean.class);
        StringSetBean model = new StringSetBean();
        model.setId("id-1");
        Set<String> input = new LinkedHashSet<>();
        input.add("a");
        input.add("b");
        model.setValue(input);

        Map<String, AttributeValue> map = schema.itemToMap(model, true);
        StringSetBean read = schema.mapToItem(map);

        AttributeConverter<?> converter = schema.converterForAttribute("value");
        assertThat(converter).isInstanceOf(SetAttributeConverter.class);
        assertThat(converter.attributeValueType()).isEqualTo(AttributeValueType.SS);
        assertThat(read.getValue()).isInstanceOf(LinkedHashSet.class)
                                   .containsExactly("a", "b");
    }

    @Test
    @DisplayName("A string-to-integer map is stored as M and read as a LinkedHashMap")
    void fromBean_whenStringIntegerMap_selectsMapConverterAndReadsLinkedHashMap() {
        TableSchema<StringIntegerMapBean> schema = beanSchema(StringIntegerMapBean.class);
        StringIntegerMapBean model = new StringIntegerMapBean();
        model.setId("id-1");
        Map<String, Integer> input = new LinkedHashMap<>();
        input.put("a", 1);
        input.put("b", 2);
        model.setValue(input);

        Map<String, AttributeValue> map = schema.itemToMap(model, true);
        StringIntegerMapBean read = schema.mapToItem(map);

        AttributeConverter<?> converter = schema.converterForAttribute("value");
        assertThat(converter).isInstanceOf(MapAttributeConverter.class);
        assertThat(converter.attributeValueType()).isEqualTo(AttributeValueType.M);
        assertThat(read.getValue()).isEqualTo(input).isInstanceOf(LinkedHashMap.class);
    }

    @Test
    @DisplayName("An enum property selects EnumAttributeConverter and round-trips")
    void fromBean_whenEnumProperty_selectsEnumConverterAndRoundTrips() {
        TableSchema<EnumBean> schema = beanSchema(EnumBean.class);
        EnumBean model = new EnumBean();
        model.setId("id-1");
        model.setValue(TestEnum.OPEN);

        Map<String, AttributeValue> map = schema.itemToMap(model, true);
        EnumBean read = schema.mapToItem(map);

        AttributeConverter<?> converter = schema.converterForAttribute("value");
        assertThat(converter).isInstanceOf(EnumAttributeConverter.class);
        assertThat(converter.attributeValueType()).isEqualTo(AttributeValueType.S);
        assertThat(map.get("value").s()).isEqualTo("OPEN");
        assertThat(read.getValue()).isEqualTo(TestEnum.OPEN);
    }

    @DynamoDbBean
    public static class StringBean {
        private String id;
        private String value;

        @DynamoDbPartitionKey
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

    @DynamoDbBean
    static class StringListBean {
        public StringListBean() {
        }

        private String id;
        private List<String> value;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public List<String> getValue() {
            return value;
        }

        public void setValue(List<String> value) {
            this.value = value;
        }
    }

    @DynamoDbBean
    static class NestedInnerBean {
        public NestedInnerBean() {
        }

        private String nestedValue;

        public String getNestedValue() {
            return nestedValue;
        }

        public void setNestedValue(String nestedValue) {
            this.nestedValue = nestedValue;
        }
    }

    @DynamoDbBean
    static class NestedOuterBean {
        public NestedOuterBean() {
        }

        private String id;
        private NestedInnerBean value;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public NestedInnerBean getValue() {
            return value;
        }

        public void setValue(NestedInnerBean value) {
            this.value = value;
        }
    }

    @DynamoDbBean
    static class NullReadBean {
        public NullReadBean() {
        }

        private String id;
        private String value;
        public int valueSetterCalls;

        @DynamoDbPartitionKey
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
            valueSetterCalls++;
            this.value = value;
        }
    }

    @DynamoDbBean(converterProviders = {
        ObjectProvider.class,
        DefaultAttributeConverterProvider.class
    })
    static class ConvertedObjectBean {
        public ConvertedObjectBean() {
        }

        private Object value;

        @DynamoDbConvertedBy(ObjectStringConverter.class)
        public Object getValue() {
            return value;
        }

        public void setValue(Object value) {
            this.value = value;
        }
    }

    @DynamoDbBean
    static class ConvertedUnsupportedBean {
        public ConvertedUnsupportedBean() {
        }

        private UnsupportedType value;

        @DynamoDbConvertedBy(UnsupportedStringConverter.class)
        public UnsupportedType getValue() {
            return value;
        }

        public void setValue(UnsupportedType value) {
            this.value = value;
        }
    }

    @DynamoDbBean
    static class ConvertedArrayListBean {
        public ConvertedArrayListBean() {
        }

        private ArrayList<String> value;

        @DynamoDbConvertedBy(ArrayListConverter.class)
        public ArrayList<String> getValue() {
            return value;
        }

        public void setValue(ArrayList<String> value) {
            this.value = value;
        }
    }

    @DynamoDbBean(converterProviders = {})
    static class EmptyProvidersBean {
        public EmptyProvidersBean() {
        }

        private String value;

        public String getValue() {
            return value;
        }

        public void setValue(String value) {
            this.value = value;
        }
    }

    @DynamoDbBean(converterProviders = {})
    static class EmptyProvidersConvertedBean {
        public EmptyProvidersConvertedBean() {
        }

        private String value;

        @DynamoDbConvertedBy(CustomStringConverter.class)
        public String getValue() {
            return value;
        }

        public void setValue(String value) {
            this.value = value;
        }
    }

    @DynamoDbBean(converterProviders = {
        UnsupportedTypeOnlyProvider.class,
        DefaultAttributeConverterProvider.class
    })
    static class UnsupportedListBean {
        public UnsupportedListBean() {
        }

        private List<UnsupportedType> value;

        public List<UnsupportedType> getValue() {
            return value;
        }

        public void setValue(List<UnsupportedType> value) {
            this.value = value;
        }
    }

    @DynamoDbBean
    static class StringCollectionBean {
        public StringCollectionBean() {
        }

        private Collection<String> value;

        public Collection<String> getValue() {
            return value;
        }

        public void setValue(Collection<String> value) {
            this.value = value;
        }
    }

    @DynamoDbBean
    static class StringSetBean {
        public StringSetBean() {
        }

        private String id;
        private Set<String> value;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public Set<String> getValue() {
            return value;
        }

        public void setValue(Set<String> value) {
            this.value = value;
        }
    }

    @DynamoDbBean
    static class StringIntegerMapBean {
        public StringIntegerMapBean() {
        }

        private String id;
        private Map<String, Integer> value;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public Map<String, Integer> getValue() {
            return value;
        }

        public void setValue(Map<String, Integer> value) {
            this.value = value;
        }
    }

    @DynamoDbBean
    static class EnumBean {
        public EnumBean() {
        }

        private String id;
        private TestEnum value;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public TestEnum getValue() {
            return value;
        }

        public void setValue(TestEnum value) {
            this.value = value;
        }
    }

    enum TestEnum {
        OPEN,
        CLOSED
    }

    static final class UnsupportedType {
        @Override
        public boolean equals(Object o) {
            return o instanceof UnsupportedType;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    static class CustomStringConverter implements AttributeConverter<String> {
        public CustomStringConverter() {
        }

        @Override
        public AttributeValue transformFrom(String input) {
            return AttributeValue.fromS("custom:" + input);
        }

        @Override
        public String transformTo(AttributeValue input) {
            String stored = input.s();
            if (stored != null && stored.startsWith("custom:")) {
                return stored.substring("custom:".length());
            }
            return stored;
        }

        @Override
        public EnhancedType<String> type() {
            return EnhancedType.of(String.class);
        }

        @Override
        public AttributeValueType attributeValueType() {
            return AttributeValueType.S;
        }
    }

    static class ObjectStringConverter implements AttributeConverter<Object> {
        public ObjectStringConverter() {
        }

        @Override
        public AttributeValue transformFrom(Object input) {
            return AttributeValue.fromS("custom");
        }

        @Override
        public Object transformTo(AttributeValue input) {
            return "custom";
        }

        @Override
        public EnhancedType<Object> type() {
            return EnhancedType.of(Object.class);
        }

        @Override
        public AttributeValueType attributeValueType() {
            return AttributeValueType.S;
        }
    }

    static class UnsupportedStringConverter implements AttributeConverter<UnsupportedType> {
        public UnsupportedStringConverter() {
        }

        @Override
        public AttributeValue transformFrom(UnsupportedType input) {
            return AttributeValue.fromS("custom");
        }

        @Override
        public UnsupportedType transformTo(AttributeValue input) {
            return new UnsupportedType();
        }

        @Override
        public EnhancedType<UnsupportedType> type() {
            return EnhancedType.of(UnsupportedType.class);
        }

        @Override
        public AttributeValueType attributeValueType() {
            return AttributeValueType.S;
        }
    }

    static class ArrayListConverter implements AttributeConverter<ArrayList<String>> {
        public ArrayListConverter() {
        }

        @Override
        public AttributeValue transformFrom(ArrayList<String> input) {
            List<AttributeValue> values = new ArrayList<>();
            for (String member : input) {
                values.add(AttributeValue.fromS(member));
            }
            return AttributeValue.fromL(values);
        }

        @Override
        public ArrayList<String> transformTo(AttributeValue input) {
            ArrayList<String> result = new ArrayList<>();
            for (AttributeValue member : input.l()) {
                result.add(member.s());
            }
            return result;
        }

        @Override
        public EnhancedType<ArrayList<String>> type() {
            return new EnhancedType<ArrayList<String>>() {
            };
        }

        @Override
        public AttributeValueType attributeValueType() {
            return AttributeValueType.L;
        }
    }

    static class ObjectProvider implements AttributeConverterProvider {
        private static final ThreadLocal<ObjectProvider> CURRENT = new ThreadLocal<>();
        private final List<EnhancedType<?>> requestedTypes = new ArrayList<>();

        public ObjectProvider() {
            CURRENT.set(this);
        }

        public static ObjectProvider current() {
            return CURRENT.get();
        }

        public static void reset() {
            CURRENT.remove();
        }

        public List<EnhancedType<?>> requestedTypes() {
            return requestedTypes;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> AttributeConverter<T> converterFor(EnhancedType<T> enhancedType) {
            requestedTypes.add(enhancedType);
            if (EnhancedType.of(Object.class).equals(enhancedType)) {
                return (AttributeConverter<T>) new ObjectStringConverter();
            }
            return null;
        }
    }

    static class UnsupportedTypeOnlyProvider implements AttributeConverterProvider {
        private static final ThreadLocal<UnsupportedTypeOnlyProvider> CURRENT =
            new ThreadLocal<>();
        private final List<EnhancedType<?>> requestedTypes = new ArrayList<>();

        public UnsupportedTypeOnlyProvider() {
            CURRENT.set(this);
        }

        public static UnsupportedTypeOnlyProvider current() {
            return CURRENT.get();
        }

        public static void reset() {
            CURRENT.remove();
        }

        public List<EnhancedType<?>> requestedTypes() {
            return requestedTypes;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> AttributeConverter<T> converterFor(EnhancedType<T> enhancedType) {
            requestedTypes.add(enhancedType);
            if (EnhancedType.of(UnsupportedType.class).equals(enhancedType)) {
                return (AttributeConverter<T>) new UnsupportedStringConverter();
            }
            return null;
        }
    }
}
