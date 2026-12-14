package software.amazon.awssdk.enhanced.dynamodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.enhanced.dynamodb.document.DocumentTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.document.EnhancedDocument;
import software.amazon.awssdk.enhanced.dynamodb.mapper.StaticTableSchema;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Tests typed item conversion through document table schemas.
 * <p>
 * The tests verify default and empty converter providers, typed scalar, list, and nested document values, and explicit
 * document nulls. They also cover null items, preconverted attribute values, schema metadata, and unsupported
 * attribute converter lookup. A custom Object converter is still covered for list and map members.
 */
public class DocumentTableSchemaConverterTest {

    @Test
    @DisplayName("The default schema provider supports typed reads")
    void mapToItem_whenDefaultSchema_installsDefaultProviderAndReadsString() {
        EnhancedType<String> type = EnhancedType.of(String.class);
        DocumentTableSchema schema = DocumentTableSchema.builder().build();
        Map<String, AttributeValue> map = Collections.singletonMap("value", AttributeValue.fromS("text"));

        EnhancedDocument document = schema.mapToItem(map);
        String read = document.get("value", type);

        assertThat(document.attributeConverterProviders())
            .contains(AttributeConverterProvider.defaultProvider());
        assertThat(read).isEqualTo("text");
    }

    @Test
    @DisplayName("The default schema provider supports typed writes")
    void itemToMap_whenTypedIntegerDocument_storesN() {
        DocumentTableSchema schema = DocumentTableSchema.builder().build();
        EnhancedDocument document = EnhancedDocument.builder()
                                                    .put("value", 7, EnhancedType.of(Integer.class))
                                                    .build();

        Map<String, AttributeValue> map = schema.itemToMap(document, false);

        assertThat(map).containsEntry("value", AttributeValue.fromN("7"));
    }

    @Test
    @DisplayName("Empty schema providers fail lazily for typed data")
    void itemToMap_whenEmptySchemaProvidersAndTypedString_throwsDocumentConverterNotFound() {
        EnhancedType<String> type = EnhancedType.of(String.class);
        DocumentTableSchema schema = DocumentTableSchema.builder()
                                                        .attributeConverterProviders(Collections.emptyList())
                                                        .build();
        EnhancedDocument document = EnhancedDocument.builder()
                                                    .put("value", "text", type)
                                                    .build();

        assertThatThrownBy(() -> schema.itemToMap(document, false))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage(documentConverterNotFoundMessage(type));
    }

    @Test
    @DisplayName("Empty schema providers preserve preconverted AttributeValue data")
    void itemToMap_whenEmptySchemaProvidersAndAttributeValue_preservesSWithoutConverterLookup() {
        DocumentTableSchema schema = DocumentTableSchema.builder()
                                                        .attributeConverterProviders(Collections.emptyList())
                                                        .build();
        EnhancedDocument document = EnhancedDocument.builder()
                                                    .attributeValueMap(Collections.singletonMap(
                                                        "value", AttributeValue.fromS("text")))
                                                    .build();

        Map<String, AttributeValue> map = schema.itemToMap(document, false);

        assertThat(map).containsEntry("value", AttributeValue.fromS("text"));
    }

    @Test
    @DisplayName("A null item write is explicitly supported")
    void itemToMap_whenNullItem_returnsNull() {
        DocumentTableSchema schema = DocumentTableSchema.builder().build();

        assertThat(schema.itemToMap(null, false)).isNull();
    }

    @Test
    @DisplayName("A null map read is explicitly supported")
    void mapToItem_whenNullMap_returnsNull() {
        DocumentTableSchema schema = DocumentTableSchema.builder().build();

        assertThat(schema.mapToItem(null)).isNull();
    }

    @Test
    @DisplayName("A false ignore-null flag retains explicit document null")
    void itemToMap_whenExplicitNullWithIgnoreNullsFalse_retainsNul() {
        DocumentTableSchema schema = DocumentTableSchema.builder().build();
        EnhancedDocument document = EnhancedDocument.builder().putNull("value").build();

        Map<String, AttributeValue> map = schema.itemToMap(document, false);

        assertThat(map).containsEntry("value", AttributeValue.fromNul(true));
    }

    @Test
    @DisplayName("A true ignore-null flag also retains explicit document null")
    void itemToMap_whenExplicitNullWithIgnoreNullsTrue_retainsNul() {
        DocumentTableSchema schema = DocumentTableSchema.builder().build();
        EnhancedDocument document = EnhancedDocument.builder().putNull("value").build();

        Map<String, AttributeValue> map = schema.itemToMap(document, true);

        assertThat(map).containsEntry("value", AttributeValue.fromNul(true));
    }

    @Test
    @DisplayName("Attribute converter lookup is unsupported")
    void converterForAttribute_whenAnyName_throwsUnsupportedOperationExceptionWithNullMessage() {
        DocumentTableSchema schema = DocumentTableSchema.builder().build();

        assertThatThrownBy(() -> schema.converterForAttribute("value"))
            .isInstanceOf(UnsupportedOperationException.class)
            .hasMessage(null);
    }

    @Test
    @DisplayName("The document schema item type is fixed as EnhancedDocument")
    void itemType_whenBuiltSchema_returnsEnhancedDocumentType() {
        DocumentTableSchema schema = DocumentTableSchema.builder().build();

        assertThat(schema.itemType()).isEqualTo(EnhancedType.of(EnhancedDocument.class));
    }

    @Test
    @DisplayName("The default schema provider converts a typed list")
    void itemToMapThenMapToItem_whenTypedStringList_roundTripsAsLAndArrayList() {
        EnhancedType<List<String>> type = EnhancedType.listOf(String.class);
        List<String> input = new ArrayList<>();
        input.add("a");
        DocumentTableSchema schema = DocumentTableSchema.builder().build();
        EnhancedDocument document = EnhancedDocument.builder()
                                                    .put("value", input, type)
                                                    .build();

        Map<String, AttributeValue> map = schema.itemToMap(document, false);
        EnhancedDocument readDocument = schema.mapToItem(map);
        List<String> read = readDocument.get("value", type);

        assertThat(map.get("value").hasL()).isTrue();
        assertThat(map.get("value").l()).containsExactly(AttributeValue.fromS("a"));
        assertThat(read).isInstanceOf(ArrayList.class).isEqualTo(input);
    }

    @Test
    @DisplayName("The default schema provider converts a typed nested document")
    void itemToMapThenMapToItem_whenSchemaBearingDocument_storesMAndReconstructsThroughSchema() {
        TableSchema<DocumentType> documentSchema = documentSchema();
        EnhancedType<DocumentType> type = EnhancedType.documentOf(DocumentType.class, documentSchema);
        DocumentTableSchema schema = DocumentTableSchema.builder().build();
        DocumentType input = new DocumentType();
        input.setName("doc");
        EnhancedDocument document = EnhancedDocument.builder()
                                                    .put("value", input, type)
                                                    .build();

        Map<String, AttributeValue> map = schema.itemToMap(document, false);
        EnhancedDocument readDocument = schema.mapToItem(map);
        DocumentType read = readDocument.get("value", type);

        assertThat(map.get("value").hasM()).isTrue();
        assertThat(map.get("value").m()).containsEntry("name", AttributeValue.fromS("doc"));
        assertThat(read.getName()).isEqualTo("doc");
    }

    @Test
    @DisplayName("Object lookup consults the merged schema provider before reporting a missing converter")
    void itemToMap_whenObjectTypeWithObjectProviderOnSchema_throwsConverterNotFoundAfterInvokingProvider() {
        AttributeConverterProvider objectProvider = mock(AttributeConverterProvider.class);
        DocumentTableSchema schema = DocumentTableSchema.builder()
                                                        .attributeConverterProviders(
                                                            objectProvider,
                                                            AttributeConverterProvider.defaultProvider())
                                                        .build();
        EnhancedDocument document = EnhancedDocument.builder()
                                                    .put("value", new Object(), EnhancedType.of(Object.class))
                                                    .build();

        assertThatThrownBy(() -> schema.itemToMap(document, false))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("Converter not found for " + EnhancedType.of(Object.class));
        verify(objectProvider).converterFor(EnhancedType.of(Object.class));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("objectProviderSuccessRows")
    @DisplayName("A custom Object converter is used for list and map members")
    void itemToMap_whenObjectProviderConvertsObject_storesCustomValue(String name,
                                                                      EnhancedType<?> attributeType,
                                                                      Object value,
                                                                      AttributeValue storedValue,
                                                                      Object expectedValue) {
        ObjectProvider provider = new ObjectProvider();
        DocumentTableSchema schema = schemaWithObjectProvider(provider);
        EnhancedDocument document = documentWithTypedValue(value, attributeType);

        Map<String, AttributeValue> stored = schema.itemToMap(document, false);
        EnhancedDocument read = schema.mapToItem(stored);

        assertThat(stored).containsEntry("value", storedValue);
        assertThat(readTypedAttribute(read, attributeType)).isEqualTo(expectedValue);
        assertThat(provider.requestedTypes()).isNotEmpty();
        assertThat(provider.requestedTypes()).allMatch(requested -> EnhancedType.of(Object.class).equals(requested));
    }

    private static TableSchema<DocumentType> documentSchema() {
        return StaticTableSchema.builder(DocumentType.class)
                                .newItemSupplier(DocumentType::new)
                                .addAttribute(String.class, a -> a.name("name")
                                                                  .getter(DocumentType::getName)
                                                                  .setter(DocumentType::setName))
                                .build();
    }

    private static String documentConverterNotFoundMessage(EnhancedType<?> type) {
        return "AttributeConverter not found for class " + type
               + ". Please add an AttributeConverterProvider for this type. If it is a default type, add the "
               + "DefaultAttributeConverterProvider to the builder.";
    }

    static final class DocumentType {
        private String name;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }
    }

    static final class ObjectStringConverter implements AttributeConverter<Object> {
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

    static final class ObjectProvider implements AttributeConverterProvider {
        private final List<EnhancedType<?>> requestedTypes = new ArrayList<>();

        @Override
        public <T> AttributeConverter<T> converterFor(EnhancedType<T> enhancedType) {
            requestedTypes.add(enhancedType);
            if (EnhancedType.of(Object.class).equals(enhancedType)) {
                return (AttributeConverter<T>) new ObjectStringConverter();
            }
            return null;
        }

        List<EnhancedType<?>> requestedTypes() {
            return requestedTypes;
        }
    }

    private static Stream<Arguments> objectProviderSuccessRows() {
        EnhancedType<List<Object>> listType = EnhancedType.listOf(Object.class);
        EnhancedType<Map<String, Object>> mapType = EnhancedType.mapOf(String.class, Object.class);
        List<Object> list = new ArrayList<>();
        list.add(new Object());
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("key", new Object());
        return Stream.of(
            Arguments.of("List", listType, list,
                         AttributeValue.fromL(Collections.singletonList(AttributeValue.fromS("custom"))),
                         Collections.singletonList("custom")),
            Arguments.of("Map", mapType, map,
                         AttributeValue.fromM(Collections.singletonMap("key", AttributeValue.fromS("custom"))),
                         Collections.singletonMap("key", "custom")));
    }

    private static EnhancedDocument documentWithTypedValue(Object value, EnhancedType<?> attributeType) {
        return EnhancedDocument.builder()
                               .put("value", value, (EnhancedType<Object>) attributeType)
                               .build();
    }

    private static Object readTypedAttribute(EnhancedDocument document, EnhancedType<?> attributeType) {
        return document.get("value", (EnhancedType<Object>) attributeType);
    }

    private static DocumentTableSchema schemaWithObjectProvider(ObjectProvider objectProvider) {
        return DocumentTableSchema.builder()
                                  .attributeConverterProviders(objectProvider,
                                                               AttributeConverterProvider.defaultProvider())
                                  .build();
    }
}
