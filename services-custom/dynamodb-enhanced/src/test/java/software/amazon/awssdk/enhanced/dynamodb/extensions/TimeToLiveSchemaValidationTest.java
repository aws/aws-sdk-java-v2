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

package software.amazon.awssdk.enhanced.dynamodb.extensions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static software.amazon.awssdk.enhanced.dynamodb.extensions.TimeToLiveExtension.AttributeTags.timeToLiveAttribute;
import static software.amazon.awssdk.enhanced.dynamodb.mapper.StaticAttributeTags.primaryPartitionKey;
import static software.amazon.awssdk.enhanced.dynamodb.mapper.StaticAttributeTags.updateBehavior;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.Test;
import software.amazon.awssdk.enhanced.dynamodb.EnhancedType;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.extensions.annotations.DynamoDbTimeToLiveAttribute;
import software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.RecordWithDefaultTTL;
import software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.RecordWithSimpleTTL;
import software.amazon.awssdk.enhanced.dynamodb.internal.extensions.TimeToLiveAttributeMetadata;
import software.amazon.awssdk.enhanced.dynamodb.internal.extensions.TimeToLiveConfiguration;
import software.amazon.awssdk.enhanced.dynamodb.mapper.StaticImmutableTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.mapper.StaticTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.mapper.UpdateBehavior;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbFlatten;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbImmutable;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbUpdateBehavior;

public class TimeToLiveSchemaValidationTest {

    @Test
    public void beanTableSchema_rejectsMultipleTtlAnnotations() {
        assertThatThrownBy(() -> TableSchema.fromBean(BeanWithTwoTtlAttributes.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("at most one @DynamoDbTimeToLiveAttribute")
            .hasMessageContaining("ttl1")
            .hasMessageContaining("ttl2");
    }

    @Test
    public void immutableTableSchema_rejectsMultipleTtlAnnotations() {
        assertThatThrownBy(() -> TableSchema.fromImmutableClass(ImmutableWithTwoTtlAttributes.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("at most one @DynamoDbTimeToLiveAttribute")
            .hasMessageContaining("ttl1")
            .hasMessageContaining("ttl2");
    }

    @Test
    public void beanTableSchema_rejectsTtlOnParentAndFlattenedNestedType() {
        assertThatThrownBy(() -> TableSchema.fromBean(BeanWithParentAndFlattenedTtl.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("at most one Time-To-Live attribute")
            .hasMessageContaining("expirationDate")
            .hasMessageContaining("nestedExpiration");
    }

    @Test
    public void beanTableSchema_withDefaultAnnotationValues_storesMetadata() {
        TableSchema<RecordWithDefaultTTL> schema = TableSchema.fromBean(RecordWithDefaultTTL.class);

        TimeToLiveAttributeMetadata metadata = TimeToLiveAttributeMetadata.find(schema.tableMetadata())
                                                                          .orElseThrow(IllegalStateException::new);

        assertThat(metadata.attributeName()).isEqualTo("expirationDate");
        assertThat(metadata.baseField()).isEqualTo("updatedDate");
        assertThat(metadata.duration()).isZero();
        assertThat(metadata.unit()).isEqualTo(ChronoUnit.SECONDS);
        assertThat(metadata.writeMode()).isEqualTo(TtlWriteMode.RECOMPUTE_WHEN_UNSET);
    }

    @Test
    public void beanTableSchema_withIfNotExistsWriteMode_storesMetadata() {
        TableSchema<BeanWithIfNotExistsMode> schema = TableSchema.fromBean(BeanWithIfNotExistsMode.class);

        TimeToLiveAttributeMetadata metadata = TimeToLiveAttributeMetadata.find(schema.tableMetadata())
                                                                          .orElseThrow(IllegalStateException::new);

        assertThat(metadata.writeMode()).isEqualTo(TtlWriteMode.UPDATE_IF_NOT_EXISTS);
        assertThat(metadata.attributeName()).isEqualTo("expirationDate");
    }

    @Test
    public void beanTableSchema_withSimpleTtlAnnotation_storesMetadataWithoutBaseField() {
        TableSchema<RecordWithSimpleTTL> schema = TableSchema.fromBean(RecordWithSimpleTTL.class);

        TimeToLiveAttributeMetadata metadata = TimeToLiveAttributeMetadata.find(schema.tableMetadata())
                                                                          .orElseThrow(IllegalStateException::new);

        assertThat(metadata.attributeName()).isEqualTo("expirationDate");
        assertThat(metadata.baseField()).isEmpty();
        assertThat(metadata.duration()).isZero();
    }

    @Test
    public void beanTableSchema_withPositiveDurationAndMissingBaseField_rejectsSchema() {
        assertThatThrownBy(() -> TableSchema.fromBean(BeanWithDurationMissingBaseField.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("baseField must be set when duration is greater than 0");
    }

    @Test
    public void beanTableSchema_rejectsTtlAnnotationOnFlattenProperty() {
        assertThatThrownBy(() -> TableSchema.fromBean(BeanWithTtlOnFlattenProperty.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("@DynamoDbTimeToLiveAttribute cannot be applied to a @DynamoDbFlatten property");
    }

    @Test
    public void beanTableSchema_withValidTtlAndUnrelatedFlatten_buildsSuccessfully() {
        TableSchema<BeanWithTtlAndFlatten> schema = TableSchema.fromBean(BeanWithTtlAndFlatten.class);

        TimeToLiveAttributeMetadata metadata = TimeToLiveAttributeMetadata.find(schema.tableMetadata())
                                                                          .orElseThrow(IllegalStateException::new);

        assertThat(metadata.attributeName()).isEqualTo("expirationDate");
    }

    @Test
    public void beanTableSchema_flattenedTtlWithParentBaseField_buildsSuccessfully() {
        TableSchema<BeanWithFlattenedTtlAndParentBase> schema =
            TableSchema.fromBean(BeanWithFlattenedTtlAndParentBase.class);

        TimeToLiveAttributeMetadata metadata = TimeToLiveAttributeMetadata.find(schema.tableMetadata())
                                                                          .orElseThrow(IllegalStateException::new);

        assertThat(metadata.attributeName()).isEqualTo("nestedExpiration");
        assertThat(metadata.baseField()).isEqualTo("updatedDate");
        assertThat(schema.attributeNames()).contains("updatedDate", "nestedExpiration");
    }

    @Test
    public void beanTableSchema_flattenedTtlReferencingMissingParentBase_rejectsWhenUsedAsRoot() {
        assertThatThrownBy(() -> TableSchema.fromBean(FlattenedNestedBeanWithTtlReferencingParentBase.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("baseField 'updatedDate'")
            .hasMessageContaining("not an attribute");
    }

    @Test
    public void immutableTableSchema_flattenedTtlWithParentBaseField_buildsSuccessfully() {
        TableSchema<ImmutableWithFlattenedTtlAndParentBase> schema =
            TableSchema.fromImmutableClass(ImmutableWithFlattenedTtlAndParentBase.class);

        TimeToLiveAttributeMetadata metadata = TimeToLiveAttributeMetadata.find(schema.tableMetadata())
                                                                          .orElseThrow(IllegalStateException::new);

        assertThat(metadata.attributeName()).isEqualTo("nestedExpiration");
        assertThat(metadata.baseField()).isEqualTo("updatedDate");
    }

    @Test
    public void staticTableSchema_flattenedTtlWithParentBaseField_buildsSuccessfully() {
        // Public build() (ROOT) must succeed for a flattened child whose baseField lives on the parent.
        TableSchema<FlattenedNestedBeanWithTtlReferencingParentBase> nested =
            StaticTableSchema.builder(FlattenedNestedBeanWithTtlReferencingParentBase.class)
                             .newItemSupplier(FlattenedNestedBeanWithTtlReferencingParentBase::new)
                             .addAttribute(Long.class, a -> a.name("nestedExpiration")
                                                             .getter(FlattenedNestedBeanWithTtlReferencingParentBase::getNestedExpiration)
                                                             .setter(FlattenedNestedBeanWithTtlReferencingParentBase::setNestedExpiration)
                                                             .tags(timeToLiveAttribute("updatedDate", 1, ChronoUnit.DAYS)))
                             .build();

        TableSchema<StaticParentWithFlattenedTtl> parent =
            StaticTableSchema.builder(StaticParentWithFlattenedTtl.class)
                             .newItemSupplier(StaticParentWithFlattenedTtl::new)
                             .addAttribute(String.class, a -> a.name("id")
                                                               .getter(StaticParentWithFlattenedTtl::getId)
                                                               .setter(StaticParentWithFlattenedTtl::setId)
                                                               .tags(primaryPartitionKey()))
                             .addAttribute(Instant.class, a -> a.name("updatedDate")
                                                                .getter(StaticParentWithFlattenedTtl::getUpdatedDate)
                                                                .setter(StaticParentWithFlattenedTtl::setUpdatedDate))
                             .flatten(nested,
                                      StaticParentWithFlattenedTtl::getNested,
                                      StaticParentWithFlattenedTtl::setNested)
                             .build();

        TimeToLiveAttributeMetadata metadata = TimeToLiveAttributeMetadata.find(parent.tableMetadata())
                                                                          .orElseThrow(IllegalStateException::new);

        assertThat(metadata.attributeName()).isEqualTo("nestedExpiration");
        assertThat(metadata.baseField()).isEqualTo("updatedDate");
        assertThatCode(() -> TimeToLiveConfiguration.validateForMappedTable(parent, TimeToLiveExtension.create()))
            .doesNotThrowAnyException();
    }

    @Test
    public void immutableTableSchema_rejectsTtlAnnotationOnFlattenProperty() {
        assertThatThrownBy(() -> TableSchema.fromImmutableClass(ImmutableWithTtlOnFlattenProperty.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("@DynamoDbTimeToLiveAttribute cannot be applied to a @DynamoDbFlatten property");
    }

    @Test
    public void beanTableSchema_rejectsTtlOnNestedDocumentAttribute() {
        assertThatThrownBy(() -> TableSchema.fromBean(BeanWithNestedDocumentTtl.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not supported on nested document attributes")
            .hasMessageContaining("@DynamoDbFlatten");
    }

    @Test
    public void beanTableSchema_rejectsTtlOnNestedDocumentListAttribute() {
        assertThatThrownBy(() -> TableSchema.fromBean(BeanWithNestedDocumentTtlList.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not supported on nested document attributes");
    }

    @Test
    public void immutableTableSchema_rejectsTtlOnNestedDocumentAttribute() {
        assertThatThrownBy(() -> TableSchema.fromImmutableClass(ImmutableWithNestedDocumentTtl.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not supported on nested document attributes")
            .hasMessageContaining("@DynamoDbFlatten");
    }

    @Test
    public void nestedDocumentClass_withTtl_buildsSuccessfullyAsRootSchema() {
        assertThatCode(() -> TableSchema.fromBean(FlattenedNestedBeanWithTtl.class))
            .doesNotThrowAnyException();
    }

    @Test
    public void staticTableSchema_rejectsTtlOnNestedDocumentAttribute() {
        TableSchema<FlattenedNestedBeanWithTtl> nested =
            StaticTableSchema.builder(FlattenedNestedBeanWithTtl.class)
                             .newItemSupplier(FlattenedNestedBeanWithTtl::new)
                             .addAttribute(String.class, a -> a.name("nestedAttribute")
                                                               .getter(FlattenedNestedBeanWithTtl::getNestedAttribute)
                                                               .setter(FlattenedNestedBeanWithTtl::setNestedAttribute))
                             .addAttribute(Long.class, a -> a.name("nestedExpiration")
                                                             .getter(FlattenedNestedBeanWithTtl::getNestedExpiration)
                                                             .setter(FlattenedNestedBeanWithTtl::setNestedExpiration)
                                                             .tags(timeToLiveAttribute("", 0, ChronoUnit.SECONDS)))
                             .build();

        assertThatThrownBy(() -> StaticTableSchema.builder(StaticParentWithNestedDocumentTtl.class)
                                                  .newItemSupplier(StaticParentWithNestedDocumentTtl::new)
                                                  .addAttribute(String.class, a -> a.name("id")
                                                                                    .getter(StaticParentWithNestedDocumentTtl::getId)
                                                                                    .setter(StaticParentWithNestedDocumentTtl::setId)
                                                                                    .tags(primaryPartitionKey()))
                                                  .addAttribute(EnhancedType.documentOf(FlattenedNestedBeanWithTtl.class,
                                                                                        nested),
                                                                a -> a.name("nested")
                                                                      .getter(StaticParentWithNestedDocumentTtl::getNested)
                                                                      .setter(StaticParentWithNestedDocumentTtl::setNested))
                                                  .build())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not supported on nested document attributes");
    }

    @Test
    public void staticImmutableTableSchema_rejectsTtlOnNestedDocumentAttribute() {
        TableSchema<ImmutableNestedWithTtl> nested =
            StaticImmutableTableSchema.builder(ImmutableNestedWithTtl.class, ImmutableNestedWithTtl.Builder.class)
                                      .newItemBuilder(ImmutableNestedWithTtl::builder, ImmutableNestedWithTtl.Builder::build)
                                      .addAttribute(Long.class, a -> a.name("nestedExpiration")
                                                                      .getter(ImmutableNestedWithTtl::nestedExpiration)
                                                                      .setter(ImmutableNestedWithTtl.Builder::nestedExpiration)
                                                                      .tags(timeToLiveAttribute("", 0, ChronoUnit.SECONDS)))
                                      .build();

        assertThatThrownBy(() ->
            StaticImmutableTableSchema.builder(ImmutableParentWithNestedDocumentTtl.class,
                                               ImmutableParentWithNestedDocumentTtl.Builder.class)
                                      .newItemBuilder(ImmutableParentWithNestedDocumentTtl::builder,
                                                      ImmutableParentWithNestedDocumentTtl.Builder::build)
                                      .addAttribute(String.class, a -> a.name("id")
                                                                        .getter(ImmutableParentWithNestedDocumentTtl::id)
                                                                        .setter(ImmutableParentWithNestedDocumentTtl.Builder::id)
                                                                        .tags(primaryPartitionKey()))
                                      .addAttribute(EnhancedType.documentOf(ImmutableNestedWithTtl.class, nested),
                                                    a -> a.name("nested")
                                                          .getter(ImmutableParentWithNestedDocumentTtl::nested)
                                                          .setter(ImmutableParentWithNestedDocumentTtl.Builder::nested))
                                      .build())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not supported on nested document attributes");
    }

    @Test
    public void staticTableSchema_withPositiveDurationAndBlankBaseField_rejectsSchema() {
        assertThatThrownBy(() -> StaticTableSchema.builder(RecordWithSimpleTTL.class)
                                                  .newItemSupplier(RecordWithSimpleTTL::new)
                                                  .addAttribute(String.class, a -> a.name("id")
                                                                                    .getter(RecordWithSimpleTTL::getId)
                                                                                    .setter(RecordWithSimpleTTL::setId)
                                                                                    .tags(primaryPartitionKey()))
                                                  .addAttribute(Long.class, a -> a.name("expirationDate")
                                                                                  .getter(RecordWithSimpleTTL::getExpirationDate)
                                                                                  .setter(RecordWithSimpleTTL::setExpirationDate)
                                                                                  .tags(timeToLiveAttribute("", 30, ChronoUnit.DAYS)))
                                                  .build())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("baseField must be set when duration is greater than 0");
    }

    @Test
    public void beanTableSchema_rejectsIntegerBaseFieldType() {
        assertThatThrownBy(() -> TableSchema.fromBean(BeanWithIntegerBaseField.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("baseField 'updatedDate'")
            .hasMessageContaining(Integer.class.getName())
            .hasMessageContaining("Supported base field types");
    }

    @Test
    public void staticTableSchema_rejectsIntegerBaseFieldType() {
        TableSchema<RecordWithIntegerBase> schema =
            StaticTableSchema.builder(RecordWithIntegerBase.class)
                             .newItemSupplier(RecordWithIntegerBase::new)
                             .addAttribute(String.class, a -> a.name("id")
                                                               .getter(RecordWithIntegerBase::getId)
                                                               .setter(RecordWithIntegerBase::setId)
                                                               .tags(primaryPartitionKey()))
                             .addAttribute(Integer.class, a -> a.name("updatedDate")
                                                                .getter(RecordWithIntegerBase::getUpdatedDate)
                                                                .setter(RecordWithIntegerBase::setUpdatedDate))
                             .addAttribute(Long.class, a -> a.name("expirationDate")
                                                             .getter(RecordWithIntegerBase::getExpirationDate)
                                                             .setter(RecordWithIntegerBase::setExpirationDate)
                                                             .tags(timeToLiveAttribute("updatedDate",
                                                                                       1,
                                                                                       ChronoUnit.DAYS)))
                             .build();

        assertThatThrownBy(() -> TimeToLiveConfiguration.validateForMappedTable(schema, TimeToLiveExtension.create()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("baseField 'updatedDate'")
            .hasMessageContaining(Integer.class.getName())
            .hasMessageContaining("Supported base field types");
    }

    @Test
    public void beanTableSchema_rejectsWriteIfNotExistsOnTtlAttribute() {
        assertThatThrownBy(() -> TableSchema.fromBean(BeanWithTtlAndWriteIfNotExists.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("WRITE_IF_NOT_EXISTS")
            .hasMessageContaining("TtlWriteMode.UPDATE_IF_NOT_EXISTS");
    }

    @Test
    public void staticTableSchema_rejectsWriteIfNotExistsOnTtlAttribute() {
        assertThatThrownBy(() -> StaticTableSchema.builder(RecordWithSimpleTTL.class)
                                                  .newItemSupplier(RecordWithSimpleTTL::new)
                                                  .addAttribute(String.class, a -> a.name("id")
                                                                                    .getter(RecordWithSimpleTTL::getId)
                                                                                    .setter(RecordWithSimpleTTL::setId)
                                                                                    .tags(primaryPartitionKey()))
                                                  .addAttribute(Long.class, a -> a.name("expirationDate")
                                                                                  .getter(RecordWithSimpleTTL::getExpirationDate)
                                                                                  .setter(RecordWithSimpleTTL::setExpirationDate)
                                                                                  .tags(timeToLiveAttribute("", 0, ChronoUnit.SECONDS),
                                                                                        updateBehavior(UpdateBehavior.WRITE_IF_NOT_EXISTS)))
                                                  .build())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("expirationDate")
            .hasMessageContaining("WRITE_IF_NOT_EXISTS")
            .hasMessageContaining("TtlWriteMode.UPDATE_IF_NOT_EXISTS");
    }

    @Test
    public void beanTableSchema_allowsWriteAlwaysOnTtlAttribute() {
        assertThat(TableSchema.fromBean(BeanWithTtlAndWriteAlways.class)).isNotNull();
    }

    @DynamoDbBean
    public static class BeanWithIntegerBaseField {
        private String id;
        private Integer updatedDate;
        private Long expirationDate;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public Integer getUpdatedDate() {
            return updatedDate;
        }

        public void setUpdatedDate(Integer updatedDate) {
            this.updatedDate = updatedDate;
        }

        @DynamoDbTimeToLiveAttribute(baseField = "updatedDate", duration = 1, unit = ChronoUnit.DAYS)
        public Long getExpirationDate() {
            return expirationDate;
        }

        public void setExpirationDate(Long expirationDate) {
            this.expirationDate = expirationDate;
        }
    }

    public static final class RecordWithIntegerBase {
        private String id;
        private Integer updatedDate;
        private Long expirationDate;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public Integer getUpdatedDate() {
            return updatedDate;
        }

        public void setUpdatedDate(Integer updatedDate) {
            this.updatedDate = updatedDate;
        }

        public Long getExpirationDate() {
            return expirationDate;
        }

        public void setExpirationDate(Long expirationDate) {
            this.expirationDate = expirationDate;
        }
    }

    @DynamoDbBean
    public static class BeanWithTtlAndWriteIfNotExists {
        private String id;
        private Long expirationDate;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        @DynamoDbTimeToLiveAttribute
        @DynamoDbUpdateBehavior(UpdateBehavior.WRITE_IF_NOT_EXISTS)
        public Long getExpirationDate() {
            return expirationDate;
        }

        public void setExpirationDate(Long expirationDate) {
            this.expirationDate = expirationDate;
        }
    }

    @DynamoDbBean
    public static class BeanWithTtlAndWriteAlways {
        private String id;
        private Long expirationDate;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        @DynamoDbTimeToLiveAttribute
        @DynamoDbUpdateBehavior(UpdateBehavior.WRITE_ALWAYS)
        public Long getExpirationDate() {
            return expirationDate;
        }

        public void setExpirationDate(Long expirationDate) {
            this.expirationDate = expirationDate;
        }
    }

    @DynamoDbBean
    public static class BeanWithTwoTtlAttributes {
        private String id;
        private Long ttl1;
        private Long ttl2;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        @DynamoDbTimeToLiveAttribute
        public Long getTtl1() {
            return ttl1;
        }

        public void setTtl1(Long ttl1) {
            this.ttl1 = ttl1;
        }

        @DynamoDbTimeToLiveAttribute
        public Long getTtl2() {
            return ttl2;
        }

        public void setTtl2(Long ttl2) {
            this.ttl2 = ttl2;
        }
    }

    @DynamoDbImmutable(builder = ImmutableWithTwoTtlAttributes.Builder.class)
    public static class ImmutableWithTwoTtlAttributes {
        private final String id;
        private final Long ttl1;
        private final Long ttl2;

        private ImmutableWithTwoTtlAttributes(Builder builder) {
            this.id = builder.id;
            this.ttl1 = builder.ttl1;
            this.ttl2 = builder.ttl2;
        }

        public static Builder builder() {
            return new Builder();
        }

        @DynamoDbPartitionKey
        public String id() {
            return id;
        }

        @DynamoDbTimeToLiveAttribute
        public Long ttl1() {
            return ttl1;
        }

        @DynamoDbTimeToLiveAttribute
        public Long ttl2() {
            return ttl2;
        }

        public static final class Builder {
            private String id;
            private Long ttl1;
            private Long ttl2;

            public Builder id(String id) {
                this.id = id;
                return this;
            }

            public Builder ttl1(Long ttl1) {
                this.ttl1 = ttl1;
                return this;
            }

            public Builder ttl2(Long ttl2) {
                this.ttl2 = ttl2;
                return this;
            }

            public ImmutableWithTwoTtlAttributes build() {
                return new ImmutableWithTwoTtlAttributes(this);
            }
        }
    }

    @DynamoDbBean
    public static class BeanWithIfNotExistsMode {
        private String id;
        private Instant updatedDate;
        private Long expirationDate;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public Instant getUpdatedDate() {
            return updatedDate;
        }

        public void setUpdatedDate(Instant updatedDate) {
            this.updatedDate = updatedDate;
        }

        @DynamoDbTimeToLiveAttribute(baseField = "updatedDate",
                                     duration = 1,
                                     unit = ChronoUnit.DAYS,
                                     writeMode = TtlWriteMode.UPDATE_IF_NOT_EXISTS)
        public Long getExpirationDate() {
            return expirationDate;
        }

        public void setExpirationDate(Long expirationDate) {
            this.expirationDate = expirationDate;
        }
    }

    @DynamoDbBean
    public static class BeanWithDurationMissingBaseField {
        private String id;
        private Long expirationDate;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        @DynamoDbTimeToLiveAttribute(duration = 30, unit = ChronoUnit.DAYS)
        public Long getExpirationDate() {
            return expirationDate;
        }

        public void setExpirationDate(Long expirationDate) {
            this.expirationDate = expirationDate;
        }
    }

    @DynamoDbBean
    public static class FlattenedNestedBean {
        private String nestedAttribute;

        public String getNestedAttribute() {
            return nestedAttribute;
        }

        public void setNestedAttribute(String nestedAttribute) {
            this.nestedAttribute = nestedAttribute;
        }
    }

    @DynamoDbBean
    public static class FlattenedNestedBeanWithTtl {
        private String nestedAttribute;
        private Long nestedExpiration;

        public String getNestedAttribute() {
            return nestedAttribute;
        }

        public void setNestedAttribute(String nestedAttribute) {
            this.nestedAttribute = nestedAttribute;
        }

        @DynamoDbTimeToLiveAttribute
        public Long getNestedExpiration() {
            return nestedExpiration;
        }

        public void setNestedExpiration(Long nestedExpiration) {
            this.nestedExpiration = nestedExpiration;
        }
    }

    @DynamoDbBean
    public static class FlattenedNestedBeanWithTtlReferencingParentBase {
        private Long nestedExpiration;

        @DynamoDbTimeToLiveAttribute(baseField = "updatedDate", duration = 1, unit = ChronoUnit.DAYS)
        public Long getNestedExpiration() {
            return nestedExpiration;
        }

        public void setNestedExpiration(Long nestedExpiration) {
            this.nestedExpiration = nestedExpiration;
        }
    }

    @DynamoDbBean
    public static class BeanWithFlattenedTtlAndParentBase {
        private String id;
        private Instant updatedDate;
        private FlattenedNestedBeanWithTtlReferencingParentBase nested;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public Instant getUpdatedDate() {
            return updatedDate;
        }

        public void setUpdatedDate(Instant updatedDate) {
            this.updatedDate = updatedDate;
        }

        @DynamoDbFlatten
        public FlattenedNestedBeanWithTtlReferencingParentBase getNested() {
            return nested;
        }

        public void setNested(FlattenedNestedBeanWithTtlReferencingParentBase nested) {
            this.nested = nested;
        }
    }

    public static final class StaticParentWithFlattenedTtl {
        private String id;
        private Instant updatedDate;
        private FlattenedNestedBeanWithTtlReferencingParentBase nested;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public Instant getUpdatedDate() {
            return updatedDate;
        }

        public void setUpdatedDate(Instant updatedDate) {
            this.updatedDate = updatedDate;
        }

        public FlattenedNestedBeanWithTtlReferencingParentBase getNested() {
            return nested;
        }

        public void setNested(FlattenedNestedBeanWithTtlReferencingParentBase nested) {
            this.nested = nested;
        }
    }

    @DynamoDbImmutable(builder = ImmutableWithFlattenedTtlAndParentBase.Builder.class)
    public static class ImmutableWithFlattenedTtlAndParentBase {
        private final String id;
        private final Instant updatedDate;
        private final FlattenedNestedBeanWithTtlReferencingParentBase nested;

        private ImmutableWithFlattenedTtlAndParentBase(Builder builder) {
            this.id = builder.id;
            this.updatedDate = builder.updatedDate;
            this.nested = builder.nested;
        }

        public static Builder builder() {
            return new Builder();
        }

        @DynamoDbPartitionKey
        public String id() {
            return id;
        }

        public Instant updatedDate() {
            return updatedDate;
        }

        @DynamoDbFlatten
        public FlattenedNestedBeanWithTtlReferencingParentBase nested() {
            return nested;
        }

        public static final class Builder {
            private String id;
            private Instant updatedDate;
            private FlattenedNestedBeanWithTtlReferencingParentBase nested;

            public Builder id(String id) {
                this.id = id;
                return this;
            }

            public Builder updatedDate(Instant updatedDate) {
                this.updatedDate = updatedDate;
                return this;
            }

            public Builder nested(FlattenedNestedBeanWithTtlReferencingParentBase nested) {
                this.nested = nested;
                return this;
            }

            public ImmutableWithFlattenedTtlAndParentBase build() {
                return new ImmutableWithFlattenedTtlAndParentBase(this);
            }
        }
    }

    @DynamoDbBean
    public static class BeanWithParentAndFlattenedTtl {
        private String id;
        private FlattenedNestedBeanWithTtl nested;
        private Long expirationDate;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        @DynamoDbFlatten
        public FlattenedNestedBeanWithTtl getNested() {
            return nested;
        }

        public void setNested(FlattenedNestedBeanWithTtl nested) {
            this.nested = nested;
        }

        @DynamoDbTimeToLiveAttribute
        public Long getExpirationDate() {
            return expirationDate;
        }

        public void setExpirationDate(Long expirationDate) {
            this.expirationDate = expirationDate;
        }
    }

    @DynamoDbBean
    public static class BeanWithTtlOnFlattenProperty {
        private String id;
        private FlattenedNestedBean nested;
        private Long expirationDate;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        @DynamoDbFlatten
        @DynamoDbTimeToLiveAttribute
        public FlattenedNestedBean getNested() {
            return nested;
        }

        public void setNested(FlattenedNestedBean nested) {
            this.nested = nested;
        }

        public Long getExpirationDate() {
            return expirationDate;
        }

        public void setExpirationDate(Long expirationDate) {
            this.expirationDate = expirationDate;
        }
    }

    @DynamoDbBean
    public static class BeanWithTtlAndFlatten {
        private String id;
        private FlattenedNestedBean nested;
        private Long expirationDate;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        @DynamoDbFlatten
        public FlattenedNestedBean getNested() {
            return nested;
        }

        public void setNested(FlattenedNestedBean nested) {
            this.nested = nested;
        }

        @DynamoDbTimeToLiveAttribute
        public Long getExpirationDate() {
            return expirationDate;
        }

        public void setExpirationDate(Long expirationDate) {
            this.expirationDate = expirationDate;
        }
    }

    @DynamoDbImmutable(builder = ImmutableWithTtlOnFlattenProperty.Builder.class)
    public static class ImmutableWithTtlOnFlattenProperty {
        private final String id;
        private final FlattenedNestedBean nested;

        private ImmutableWithTtlOnFlattenProperty(Builder builder) {
            this.id = builder.id;
            this.nested = builder.nested;
        }

        public static Builder builder() {
            return new Builder();
        }

        @DynamoDbPartitionKey
        public String id() {
            return id;
        }

        @DynamoDbFlatten
        @DynamoDbTimeToLiveAttribute
        public FlattenedNestedBean nested() {
            return nested;
        }

        public static final class Builder {
            private String id;
            private FlattenedNestedBean nested;

            public Builder id(String id) {
                this.id = id;
                return this;
            }

            public Builder nested(FlattenedNestedBean nested) {
                this.nested = nested;
                return this;
            }

            public ImmutableWithTtlOnFlattenProperty build() {
                return new ImmutableWithTtlOnFlattenProperty(this);
            }
        }
    }

    @DynamoDbBean
    public static class BeanWithNestedDocumentTtl {
        private String id;
        private FlattenedNestedBeanWithTtl nested;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public FlattenedNestedBeanWithTtl getNested() {
            return nested;
        }

        public void setNested(FlattenedNestedBeanWithTtl nested) {
            this.nested = nested;
        }
    }

    @DynamoDbBean
    public static class BeanWithNestedDocumentTtlList {
        private String id;
        private List<FlattenedNestedBeanWithTtl> nestedList;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public List<FlattenedNestedBeanWithTtl> getNestedList() {
            return nestedList;
        }

        public void setNestedList(List<FlattenedNestedBeanWithTtl> nestedList) {
            this.nestedList = nestedList;
        }
    }

    @DynamoDbImmutable(builder = ImmutableWithNestedDocumentTtl.Builder.class)
    public static class ImmutableWithNestedDocumentTtl {
        private final String id;
        private final ImmutableNestedWithTtl nested;

        private ImmutableWithNestedDocumentTtl(Builder builder) {
            this.id = builder.id;
            this.nested = builder.nested;
        }

        public static Builder builder() {
            return new Builder();
        }

        @DynamoDbPartitionKey
        public String id() {
            return id;
        }

        public ImmutableNestedWithTtl nested() {
            return nested;
        }

        public static final class Builder {
            private String id;
            private ImmutableNestedWithTtl nested;

            public Builder id(String id) {
                this.id = id;
                return this;
            }

            public Builder nested(ImmutableNestedWithTtl nested) {
                this.nested = nested;
                return this;
            }

            public ImmutableWithNestedDocumentTtl build() {
                return new ImmutableWithNestedDocumentTtl(this);
            }
        }
    }

    @DynamoDbImmutable(builder = ImmutableNestedWithTtl.Builder.class)
    public static class ImmutableNestedWithTtl {
        private final Long nestedExpiration;

        private ImmutableNestedWithTtl(Builder builder) {
            this.nestedExpiration = builder.nestedExpiration;
        }

        public static Builder builder() {
            return new Builder();
        }

        @DynamoDbTimeToLiveAttribute
        public Long nestedExpiration() {
            return nestedExpiration;
        }

        public static final class Builder {
            private Long nestedExpiration;

            public Builder nestedExpiration(Long nestedExpiration) {
                this.nestedExpiration = nestedExpiration;
                return this;
            }

            public ImmutableNestedWithTtl build() {
                return new ImmutableNestedWithTtl(this);
            }
        }
    }

    public static final class StaticParentWithNestedDocumentTtl {
        private String id;
        private FlattenedNestedBeanWithTtl nested;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public FlattenedNestedBeanWithTtl getNested() {
            return nested;
        }

        public void setNested(FlattenedNestedBeanWithTtl nested) {
            this.nested = nested;
        }
    }

    public static final class ImmutableParentWithNestedDocumentTtl {
        private final String id;
        private final ImmutableNestedWithTtl nested;

        private ImmutableParentWithNestedDocumentTtl(Builder builder) {
            this.id = builder.id;
            this.nested = builder.nested;
        }

        public static Builder builder() {
            return new Builder();
        }

        public String id() {
            return id;
        }

        public ImmutableNestedWithTtl nested() {
            return nested;
        }

        public static final class Builder {
            private String id;
            private ImmutableNestedWithTtl nested;

            public Builder id(String id) {
                this.id = id;
                return this;
            }

            public Builder nested(ImmutableNestedWithTtl nested) {
                this.nested = nested;
                return this;
            }

            public ImmutableParentWithNestedDocumentTtl build() {
                return new ImmutableParentWithNestedDocumentTtl(this);
            }
        }
    }
}
