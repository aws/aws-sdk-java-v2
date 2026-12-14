package software.amazon.awssdk.enhanced.dynamodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import software.amazon.awssdk.enhanced.dynamodb.document.DocumentTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.document.EnhancedDocument;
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
            .hasMessage(missingConverterMessage(EnhancedType.of(Object.class)));
    }

    @ParameterizedTest
    @EnumSource(TableSchemaType.class)
    @DisplayName("An unsupported attribute has no converter")
    void lookup_whenUnsupportedTypeHasNoConverter_throws(TableSchemaType schemaType) {
        assertThatThrownBy(schemaType::resolveUnsupported)
            .isInstanceOf(IllegalStateException.class)
            .hasMessage(missingConverterMessage(EnhancedType.of(UnsupportedType.class)));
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
            .hasMessage(missingConverterMessage(EnhancedType.of(CustomType.class)));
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
            .hasMessage(missingConverterMessage(type));
    }

    @ParameterizedTest
    @EnumSource(TableSchemaType.class)
    @DisplayName("An Object collection member has no converter")
    void lookup_whenObjectListMemberHasNoConverter_throws(TableSchemaType schemaType) {
        assertThatThrownBy(schemaType::resolveObjectListMember)
            .isInstanceOf(IllegalStateException.class)
            .hasMessage(schemaType.missingObjectListMemberMessage());
    }

    @ParameterizedTest
    @EnumSource(TableSchemaType.class)
    @DisplayName("A custom Object converter is used when the provider returns one")
    void lookup_whenObjectProviderReturnsConverter_selectsObjectConverter(TableSchemaType schemaType) {
        assertThat(schemaType.customObjectConverter()).isInstanceOf(ObjectStringConverter.class);
    }

    private static String missingConverterMessage(EnhancedType<?> type) {
        return "Converter not found for " + type;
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
                                     new NullProvider(), DefaultAttributeConverterProvider.create())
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
                                       new NullProvider(), DefaultAttributeConverterProvider.create())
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
                                new CustomType(),
                                provider,
                                AttributeConverterProvider.defaultProvider());
                return provider.converter();
            }

            @Override
            AttributeConverter<?> nullProviderThenDefault() {
                convertDocument(EnhancedType.of(String.class),
                                "text",
                                new NullProvider(),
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
                                new Object(),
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

        private String missingObjectListMemberMessage() {
            EnhancedType<List<Object>> listType = EnhancedType.listOf(Object.class);
            if (this == DOCUMENT) {
                return missingConverterMessage(EnhancedType.of(Object.class));
            }
            return missingConverterMessage(EnhancedType.of(Object.class))
                   + " (element of " + listType + "). "
                   + "DefaultAttributeConverterProvider resolves collection element "
                   + "types only from its own converters.";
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
        NullProvider.class,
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
        NullProvider.class,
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

    public static final class UnsupportedType {
    }

    public static final class CustomType {
    }

    public static final class CustomTypeConverter implements AttributeConverter<CustomType> {
        @Override
        public AttributeValue transformFrom(CustomType input) {
            return AttributeValue.fromS("custom");
        }

        @Override
        public CustomType transformTo(AttributeValue input) {
            return new CustomType();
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

    public static final class ObjectStringConverter implements AttributeConverter<Object> {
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

    public static class NullProvider implements AttributeConverterProvider {
        @Override
        public <T> AttributeConverter<T> converterFor(EnhancedType<T> enhancedType) {
            return null;
        }
    }

    public static class ThrowingProvider implements AttributeConverterProvider {
        @Override
        public <T> AttributeConverter<T> converterFor(EnhancedType<T> enhancedType) {
            throw new IllegalArgumentException(
                "Attribute converter provider failed while looking up " + enhancedType);
        }
    }

    public static class ObjectProvider implements AttributeConverterProvider {
        private final ObjectStringConverter converter = new ObjectStringConverter();

        @Override
        @SuppressWarnings("unchecked")
        public <T> AttributeConverter<T> converterFor(EnhancedType<T> enhancedType) {
            if (EnhancedType.of(Object.class).equals(enhancedType)) {
                return (AttributeConverter<T>) converter;
            }
            return null;
        }

        private ObjectStringConverter converter() {
            return converter;
        }
    }
}
