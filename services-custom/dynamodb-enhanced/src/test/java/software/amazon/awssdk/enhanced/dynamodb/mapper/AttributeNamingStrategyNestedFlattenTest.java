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
import static software.amazon.awssdk.enhanced.dynamodb.internal.AttributeValues.nullAttributeValue;
import static software.amazon.awssdk.enhanced.dynamodb.internal.AttributeValues.stringValue;
import static software.amazon.awssdk.enhanced.dynamodb.mapper.StaticAttributeTags.primaryPartitionKey;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.enhanced.dynamodb.EnhancedType;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.mapper.NamingNestedBeans.CityBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.NamingNestedBeans.CityImmutable;
import software.amazon.awssdk.enhanced.dynamodb.mapper.NamingNestedBeans.OuterCycle;
import software.amazon.awssdk.enhanced.dynamodb.mapper.NamingNestedBeans.ParentBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.NamingNestedBeans.ParentImmutable;
import software.amazon.awssdk.enhanced.dynamodb.mapper.NamingNestedBeans.RecursiveBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.NamingNestedBeans.RecursiveImmutable;
import software.amazon.awssdk.enhanced.dynamodb.mapper.NamingNestedBeans.SuppliedCity;
import software.amazon.awssdk.enhanced.dynamodb.mapper.NamingNestedBeans.SuppliedParent;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbAttribute;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbFlatten;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbImmutable;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Checks nested and flattened names.
 * A discovered child inherits the parent strategy. A supplied schema keeps the names it already resolved.
 */
class AttributeNamingStrategyNestedFlattenTest {

    /**
     * Returns the four built-in strategies and the custom strategy.
     */
    static Stream<Arguments> strategies() {
        return AttributeNamingCases.builtInAndCustom();
    }

    @ParameterizedTest
    @MethodSource("strategies")
    void fromBean_whenChildIsDiscovered_childInheritsStrategy(String label, AttributeNamingStrategy strategy) {
        TableSchema<ParentBean> schema = TableSchema.fromBean(BeanTableSchemaParams.builder(ParentBean.class)
                                                                                   .attributeNamingStrategy(strategy)
                                                                                   .build());
        CityBean city = city("Rome", "RM");
        ParentBean item = new ParentBean();
        item.setId("key");
        item.setHomeCity(city);
        item.setCityRecord(CityImmutable.builder().cityName("Paris").code("PR").build());
        item.setCityList(Collections.singletonList(city));
        item.setCityMap(Collections.singletonMap("rome", city));
        item.setFlatCity(city("Milan", "MI"));

        Map<String, AttributeValue> stored = schema.itemToMap(item, true);
        String cityName = AttributeNamingCases.storedName(strategy, "cityName");

        assertThat(stored.get(AttributeNamingCases.storedName(strategy, "homeCity")).m())
            .containsEntry(cityName, stringValue("Rome"))
            .containsEntry("CITY", stringValue("RM"));
        assertThat(stored.get(AttributeNamingCases.storedName(strategy, "cityRecord")).m())
            .containsEntry(cityName, stringValue("Paris"))
            .containsEntry("CITY", stringValue("PR"));
        assertThat(stored.get(AttributeNamingCases.storedName(strategy, "cityList")).l().get(0).m())
            .containsEntry(cityName, stringValue("Rome"));
        assertThat(stored.get(AttributeNamingCases.storedName(strategy, "cityMap")).m().get("rome").m())
            .containsEntry(cityName, stringValue("Rome"));
        assertThat(stored).containsEntry(cityName, stringValue("Milan"));
        assertThat(stored).containsEntry("CITY", stringValue("MI"));
        assertThat(stored).doesNotContainKey(AttributeNamingCases.storedName(strategy, "flatCity"));
        assertThat(label).isNotBlank();
    }

    @ParameterizedTest
    @MethodSource("strategies")
    void fromImmutableClass_whenChildIsDiscovered_childInheritsStrategy(String label,
                                                                        AttributeNamingStrategy strategy) {
        TableSchema<ParentImmutable> schema = TableSchema.fromImmutableClass(
            ImmutableTableSchemaParams.builder(ParentImmutable.class)
                                      .attributeNamingStrategy(strategy)
                                      .build());
        ParentImmutable item = ParentImmutable.builder()
                                              .id("key")
                                              .homeCity(city("Rome", "RM"))
                                              .flatCity(city("Milan", "MI"))
                                              .build();
        Map<String, AttributeValue> stored = schema.itemToMap(item, true);
        String cityName = AttributeNamingCases.storedName(strategy, "cityName");

        assertThat(stored.get(AttributeNamingCases.storedName(strategy, "homeCity")).m())
            .containsEntry(cityName, stringValue("Rome"))
            .containsEntry("CITY", stringValue("RM"));
        assertThat(stored).containsEntry(cityName, stringValue("Milan"));
        assertThat(stored).doesNotContainKey(AttributeNamingCases.storedName(strategy, "flatCity"));
        assertThat(label).isNotBlank();
    }

    @Test
    void fromBean_whenNestedChildIsNull_doesNotWriteAMapAndReadsNull() {
        TableSchema<ParentBean> schema = TableSchema.fromBean(
            BeanTableSchemaParams.builder(ParentBean.class)
                                 .attributeNamingStrategy(BuiltInAttributeNamingStrategy.LOWER_SNAKE_CASE)
                                 .build());
        ParentBean item = new ParentBean();
        item.setId("key");

        Map<String, AttributeValue> stored = schema.itemToMap(item, false);

        assertThat(stored).containsEntry("home_city", nullAttributeValue());
        assertThat(schema.mapToItem(stored).getHomeCity()).isNull();
        assertThat(schema.itemToMap(item, true)).doesNotContainKey("home_city");
    }

    @Test
    void staticTableSchema_whenSuppliedChildUsesAnotherStrategy_eachSchemaKeepsItsNames() {
        TableSchema<SuppliedCity> child = StaticTableSchema.builder(SuppliedCity.class)
                                                           .newItemSupplier(SuppliedCity::new)
                                                           .attributeNamingStrategy(BuiltInAttributeNamingStrategy.LOWER_SNAKE_CASE)
                                                           .addAttribute(String.class, attribute -> attribute.name("cityName")
                                                                                                            .getter(SuppliedCity::getCityName)
                                                                                                            .setter(SuppliedCity::setCityName))
                                                           .build();
        TableSchema<SuppliedParent> parent = StaticTableSchema.builder(SuppliedParent.class)
                                                              .newItemSupplier(SuppliedParent::new)
                                                              .attributeNamingStrategy(BuiltInAttributeNamingStrategy.UPPER_SNAKE_CASE)
                                                              .addAttribute(String.class, attribute -> attribute.name("customerId")
                                                                                                               .getter(SuppliedParent::getCustomerId)
                                                                                                               .setter(SuppliedParent::setCustomerId)
                                                                                                               .tags(primaryPartitionKey()))
                                                              .addAttribute(EnhancedType.documentOf(SuppliedCity.class, child),
                                                                            attribute -> attribute.name("cityRecord")
                                                                                                 .getter(SuppliedParent::getCityRecord)
                                                                                                 .setter(SuppliedParent::setCityRecord))
                                                              .flatten(child, SuppliedParent::getFlatCity, SuppliedParent::setFlatCity)
                                                              .build();
        SuppliedCity city = new SuppliedCity();
        city.setCityName("Rome");
        SuppliedParent item = new SuppliedParent();
        item.setCustomerId("c-1");
        item.setCityRecord(city);
        item.setFlatCity(city);

        Map<String, AttributeValue> stored = parent.itemToMap(item, true);

        assertThat(stored).containsEntry("CUSTOMER_ID", stringValue("c-1"));
        assertThat(stored).containsEntry("city_name", stringValue("Rome"));
        assertThat(stored.get("CITY_RECORD").m()).containsEntry("city_name", stringValue("Rome"));
        assertThat(stored).doesNotContainKey("CITY_NAME");
    }

    @Test
    void staticTableSchema_whenSuppliedChildHasNoStrategy_parentDoesNotTransformThoseNames() {
        TableSchema<SuppliedCity> child = StaticTableSchema.builder(SuppliedCity.class)
                                                           .newItemSupplier(SuppliedCity::new)
                                                           .addAttribute(String.class, attribute -> attribute.name("cityName")
                                                                                                            .getter(SuppliedCity::getCityName)
                                                                                                            .setter(SuppliedCity::setCityName))
                                                           .build();
        TableSchema<SuppliedParent> parent = StaticTableSchema.builder(SuppliedParent.class)
                                                              .newItemSupplier(SuppliedParent::new)
                                                              .attributeNamingStrategy(BuiltInAttributeNamingStrategy.LOWER_SNAKE_CASE)
                                                              .addAttribute(String.class, attribute -> attribute.name("customerId")
                                                                                                               .getter(SuppliedParent::getCustomerId)
                                                                                                               .setter(SuppliedParent::setCustomerId)
                                                                                                               .tags(primaryPartitionKey()))
                                                              .flatten(child, SuppliedParent::getFlatCity, SuppliedParent::setFlatCity)
                                                              .build();
        SuppliedCity city = new SuppliedCity();
        city.setCityName("Rome");
        SuppliedParent item = new SuppliedParent();
        item.setCustomerId("c-1");
        item.setFlatCity(city);

        Map<String, AttributeValue> stored = parent.itemToMap(item, true);

        assertThat(stored).containsEntry("customer_id", stringValue("c-1"));
        assertThat(stored).containsEntry("cityName", stringValue("Rome"));
        assertThat(stored).doesNotContainKey("city_name");
    }

    @Test
    void staticTableSchema_whenExtended_keepsNamesResolvedByTheParentSchema() {
        TableSchema<SuppliedParent> base = StaticTableSchema.builder(SuppliedParent.class)
                                                            .newItemSupplier(SuppliedParent::new)
                                                            .addAttribute(String.class, attribute -> attribute.name("customerId")
                                                                                                             .getter(SuppliedParent::getCustomerId)
                                                                                                             .setter(SuppliedParent::setCustomerId)
                                                                                                             .tags(primaryPartitionKey()))
                                                            .build();
        TableSchema<SuppliedParent> extended = StaticTableSchema.builder(SuppliedParent.class)
                                                                .newItemSupplier(SuppliedParent::new)
                                                                .attributeNamingStrategy(BuiltInAttributeNamingStrategy.LOWER_SNAKE_CASE)
                                                                .extend((StaticTableSchema<SuppliedParent>) base)
                                                                .addAttribute(String.class, attribute -> attribute.name("orderId")
                                                                                                                 .getter(SuppliedParent::getOrderId)
                                                                                                                 .setter(SuppliedParent::setOrderId))
                                                                .build();

        assertThat(extended.attributeNames()).contains("customerId", "order_id");
    }

    @ParameterizedTest
    @MethodSource("strategies")
    void fromBean_whenTypeContainsItself_constructionFinishes(String label, AttributeNamingStrategy strategy) {
        TableSchema<RecursiveBean> schema = TableSchema.fromBean(BeanTableSchemaParams.builder(RecursiveBean.class)
                                                                                      .attributeNamingStrategy(strategy)
                                                                                      .build());
        RecursiveBean child = new RecursiveBean();
        child.setId("child");
        child.setCityName("Paris");
        RecursiveBean item = new RecursiveBean();
        item.setId("parent");
        item.setCityName("Rome");
        item.setChild(child);
        item.setChildren(Collections.singletonList(child));

        Map<String, AttributeValue> stored = schema.itemToMap(item, true);
        String cityName = AttributeNamingCases.storedName(strategy, "cityName");

        assertThat(stored).containsEntry(cityName, stringValue("Rome"));
        assertThat(stored.get(AttributeNamingCases.storedName(strategy, "child")).m())
            .containsEntry(cityName, stringValue("Paris"));
        assertThat(stored.get(AttributeNamingCases.storedName(strategy, "children")).l().get(0).m())
            .containsEntry(cityName, stringValue("Paris"));
        assertThat(label).isNotBlank();
    }

    @ParameterizedTest
    @MethodSource("strategies")
    void fromImmutableClass_whenTypeContainsItself_constructionFinishes(String label,
                                                                        AttributeNamingStrategy strategy) {
        TableSchema<RecursiveImmutable> schema = TableSchema.fromImmutableClass(
            ImmutableTableSchemaParams.builder(RecursiveImmutable.class)
                                      .attributeNamingStrategy(strategy)
                                      .build());
        RecursiveImmutable child = RecursiveImmutable.builder().id("child").cityName("Paris").build();
        RecursiveImmutable item = RecursiveImmutable.builder().id("parent").cityName("Rome").child(child).build();
        String cityName = AttributeNamingCases.storedName(strategy, "cityName");

        assertThat(schema.itemToMap(item, true).get(AttributeNamingCases.storedName(strategy, "child")).m())
            .containsEntry(cityName, stringValue("Paris"));
        assertThat(label).isNotBlank();
    }

    @ParameterizedTest
    @MethodSource("strategies")
    void fromBean_whenCycleCrossesAnotherBean_constructionFinishes(String label, AttributeNamingStrategy strategy) {
        TableSchema<OuterCycle> schema = TableSchema.fromBean(BeanTableSchemaParams.builder(OuterCycle.class)
                                                                                   .attributeNamingStrategy(strategy)
                                                                                   .build());

        assertThat(schema.attributeNames()).contains(AttributeNamingCases.storedName(strategy, "inner"));
        assertThat(label).isNotBlank();
    }

    @Test
    void fromBean_whenFlattenedMapKeyMatchesAttribute_itemToMapFails() {
        TableSchema<FlattenedKeyBean> schema =
            TableSchema.fromBean(BeanTableSchemaParams.builder(FlattenedKeyBean.class)
                                                      .attributeNamingStrategy(BuiltInAttributeNamingStrategy.LOWER_SNAKE_CASE)
                                                      .build());
        FlattenedKeyBean safe = new FlattenedKeyBean();
        safe.setId("key");
        safe.setCustomerId("c-1");
        safe.setLabels(Collections.singletonMap("rome", "RM"));

        assertThat(schema.attributeNames()).contains("customer_id");
        assertThat(schema.itemToMap(safe, true)).containsEntry("rome", stringValue("RM"));

        FlattenedKeyBean clash = new FlattenedKeyBean();
        clash.setId("key");
        clash.setCustomerId("c-1");
        Map<String, String> labels = new HashMap<>();
        labels.put("customer_id", "c-1");
        clash.setLabels(labels);
        assertThatThrownBy(() -> schema.itemToMap(clash, true))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("customer_id");
    }

    @Test
    void fromBean_whenExplicitNameMatchesFlattenedMapKey_itemToMapFails() {
        TableSchema<ExplicitKeyBean> schema =
            TableSchema.fromBean(BeanTableSchemaParams.builder(ExplicitKeyBean.class)
                                                      .attributeNamingStrategy(BuiltInAttributeNamingStrategy.LOWER_SNAKE_CASE)
                                                      .build());
        ExplicitKeyBean safe = new ExplicitKeyBean();
        safe.setId("key");
        safe.setStored("c-1");
        safe.setLabels(Collections.singletonMap("rome", "RM"));

        assertThat(schema.attributeNames()).contains("customer_id");
        assertThat(schema.itemToMap(safe, true)).containsEntry("rome", stringValue("RM"));

        ExplicitKeyBean clash = new ExplicitKeyBean();
        clash.setId("key");
        clash.setStored("c-1");
        clash.setLabels(Collections.singletonMap("customer_id", "c-1"));
        assertThatThrownBy(() -> schema.itemToMap(clash, true))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("customer_id");
    }

    @Test
    void fromBean_whenImmutableHoldsABean_storesLiteralNamesAtEachLevel() {
        TableSchema<DeepOuter> schema =
            TableSchema.fromBean(BeanTableSchemaParams.builder(DeepOuter.class)
                                                      .attributeNamingStrategy(BuiltInAttributeNamingStrategy.LOWER_SNAKE_CASE)
                                                      .build());
        DeepInner inner = new DeepInner();
        inner.setCityName("Rome");
        inner.setLabels(Collections.singletonMap("rome", "RM"));
        DeepOuter item = new DeepOuter();
        item.setId("key");
        item.setMiddle(DeepMiddle.builder().detail(inner).build());

        Map<String, AttributeValue> detail = schema.itemToMap(item, true).get("middle").m().get("detail").m();
        assertThat(detail).containsEntry("city_name", stringValue("Rome"));
        assertThat(detail.get("labels").m()).containsKey("rome");
    }

    /**
     * Returns a city bean with the given values.
     */
    private static CityBean city(String cityName, String code) {
        CityBean city = new CityBean();
        city.setCityName(cityName);
        city.setCode(code);
        return city;
    }

    /**
     * A flattened map can reuse a name that another attribute already stores.
     */
    @DynamoDbBean
    public static class FlattenedKeyBean {
        private String id;
        private String customerId;
        private Map<String, String> labels = new HashMap<>();

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getCustomerId() {
            return customerId;
        }

        public void setCustomerId(String customerId) {
            this.customerId = customerId;
        }

        @DynamoDbFlatten
        public Map<String, String> getLabels() {
            return labels;
        }

        public void setLabels(Map<String, String> labels) {
            this.labels = labels;
        }
    }

    /**
     * An annotated name can match a flattened map key supplied by the caller.
     */
    @DynamoDbBean
    public static class ExplicitKeyBean {
        private String id;
        private String stored;
        private Map<String, String> labels = new HashMap<>();

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        @DynamoDbAttribute("customer_id")
        public String getStored() {
            return stored;
        }

        public void setStored(String stored) {
            this.stored = stored;
        }

        @DynamoDbFlatten
        public Map<String, String> getLabels() {
            return labels;
        }

        public void setLabels(Map<String, String> labels) {
            this.labels = labels;
        }
    }

    /**
     * A bean that holds an immutable model.
     */
    @DynamoDbBean
    public static class DeepOuter {
        private String id;
        private DeepMiddle middle;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public DeepMiddle getMiddle() {
            return middle;
        }

        public void setMiddle(DeepMiddle middle) {
            this.middle = middle;
        }
    }

    /**
     * An immutable model that holds another bean.
     */
    @DynamoDbImmutable(builder = DeepMiddle.Builder.class)
    public static final class DeepMiddle {
        private final DeepInner detail;

        private DeepMiddle(Builder builder) {
            this.detail = builder.detail;
        }

        /**
         * Returns a new builder.
         */
        public static Builder builder() {
            return new Builder();
        }

        public DeepInner detail() {
            return detail;
        }

        /**
         * Builds a {@link DeepMiddle}.
         */
        public static final class Builder {
            private DeepInner detail;

            /**
             * Sets the inner bean.
             */
            public Builder detail(DeepInner detail) {
                this.detail = detail;
                return this;
            }

            /**
             * Returns the immutable model.
             */
            public DeepMiddle build() {
                return new DeepMiddle(this);
            }
        }
    }

    /**
     * The bean held by {@link DeepMiddle}.
     */
    @DynamoDbBean
    public static class DeepInner {
        private String cityName;
        private Map<String, String> labels = new HashMap<>();

        public String getCityName() {
            return cityName;
        }

        public void setCityName(String cityName) {
            this.cityName = cityName;
        }

        public Map<String, String> getLabels() {
            return labels;
        }

        public void setLabels(Map<String, String> labels) {
            this.labels = labels;
        }
    }
}
