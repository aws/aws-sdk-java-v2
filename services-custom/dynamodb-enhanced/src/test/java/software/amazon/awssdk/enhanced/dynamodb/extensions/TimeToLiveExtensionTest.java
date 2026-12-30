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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static software.amazon.awssdk.enhanced.dynamodb.extensions.TimeToLiveExtension.AttributeTags.timeToLiveAttribute;
import static software.amazon.awssdk.enhanced.dynamodb.mapper.StaticAttributeTags.primaryPartitionKey;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.Test;
import software.amazon.awssdk.enhanced.dynamodb.AttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.AttributeValueType;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClientExtension;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbExtensionContext;
import software.amazon.awssdk.enhanced.dynamodb.EnhancedType;
import software.amazon.awssdk.enhanced.dynamodb.OperationContext;
import software.amazon.awssdk.enhanced.dynamodb.TableMetadata;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.InstantAsStringAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.LocalDateAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.LocalDateTimeAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.LocalTimeAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.LongAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.StringAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.internal.converter.attribute.ZonedDateTimeAsStringAttributeConverter;
import software.amazon.awssdk.enhanced.dynamodb.internal.client.ExtensionResolver;
import software.amazon.awssdk.enhanced.dynamodb.internal.extensions.ChainExtension;
import software.amazon.awssdk.enhanced.dynamodb.internal.extensions.DefaultDynamoDbExtensionContext;
import software.amazon.awssdk.enhanced.dynamodb.internal.extensions.TimeToLiveAttributeMetadata;
import software.amazon.awssdk.enhanced.dynamodb.internal.operations.DefaultOperationContext;
import software.amazon.awssdk.enhanced.dynamodb.internal.operations.OperationName;
import software.amazon.awssdk.enhanced.dynamodb.mapper.StaticAttributeTag;
import software.amazon.awssdk.enhanced.dynamodb.mapper.StaticTableMetadata;
import software.amazon.awssdk.enhanced.dynamodb.mapper.StaticTableSchema;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

public class TimeToLiveExtensionTest {
    private static final String TABLE_NAME = "table-name";
    private static final OperationContext PRIMARY_CONTEXT =
        DefaultOperationContext.create(TABLE_NAME, TableMetadata.primaryIndexName());

    private static final TableSchema<TaggedTtlItem> TAGGED_TTL_SCHEMA =
        StaticTableSchema.builder(TaggedTtlItem.class)
                         .newItemSupplier(TaggedTtlItem::new)
                         .addAttribute(String.class, a -> a.name("id")
                                                           .getter(TaggedTtlItem::getId)
                                                           .setter(TaggedTtlItem::setId)
                                                           .tags(primaryPartitionKey()))
                         .addAttribute(Instant.class, a -> a.name("baseTimestamp")
                                                            .getter(TaggedTtlItem::getBaseTimestamp)
                                                            .setter(TaggedTtlItem::setBaseTimestamp))
                         .addAttribute(Long.class, a -> a.name("expiresAt")
                                                         .getter(TaggedTtlItem::getExpiresAt)
                                                         .setter(TaggedTtlItem::setExpiresAt)
                                                         .tags(timeToLiveAttribute("baseTimestamp", 5, ChronoUnit.MINUTES)))
                         .build();

    private static final TableSchema<TaggedTtlItem> TAGGED_TTL_IF_NOT_EXISTS_SCHEMA =
        StaticTableSchema.builder(TaggedTtlItem.class)
                         .newItemSupplier(TaggedTtlItem::new)
                         .addAttribute(String.class, a -> a.name("id")
                                                           .getter(TaggedTtlItem::getId)
                                                           .setter(TaggedTtlItem::setId)
                                                           .tags(primaryPartitionKey()))
                         .addAttribute(Instant.class, a -> a.name("baseTimestamp")
                                                            .getter(TaggedTtlItem::getBaseTimestamp)
                                                            .setter(TaggedTtlItem::setBaseTimestamp))
                         .addAttribute(Long.class, a -> a.name("expiresAt")
                                                         .getter(TaggedTtlItem::getExpiresAt)
                                                         .setter(TaggedTtlItem::setExpiresAt)
                                                         .tags(timeToLiveAttribute("baseTimestamp",
                                                                                   5,
                                                                                   ChronoUnit.MINUTES,
                                                                                   TtlWriteMode.UPDATE_IF_NOT_EXISTS)))
                         .build();

    private static final TableSchema<NoTtlItem> NO_TTL_SCHEMA =
        StaticTableSchema.builder(NoTtlItem.class)
                         .newItemSupplier(NoTtlItem::new)
                         .addAttribute(String.class, a -> a.name("id")
                                                           .getter(NoTtlItem::getId)
                                                           .setter(NoTtlItem::setId)
                                                           .tags(primaryPartitionKey()))
                         .addAttribute(Instant.class, a -> a.name("baseTimestamp")
                                                            .getter(NoTtlItem::getBaseTimestamp)
                                                            .setter(NoTtlItem::setBaseTimestamp))
                         .build();

    private final TimeToLiveExtension extension = TimeToLiveExtension.create();

    @Test
    public void builderAndCreate_returnUsableExtensionInstances() {
        assertThat(TimeToLiveExtension.builder().build()).isNotNull().isInstanceOf(TimeToLiveExtension.class);
        assertThat(TimeToLiveExtension.create()).isNotNull().isInstanceOf(TimeToLiveExtension.class);
    }

    @Test
    public void beforeWrite_withoutTtlMetadata_returnsNoTransformation() {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("id", AttributeValue.builder().s("id-1").build());
        item.put("baseTimestamp", InstantAsStringAttributeConverter.create().transformFrom(Instant.parse("2024-01-01T00:00:00Z")));

        WriteModification result = extension.beforeWrite(defaultContext(item, NO_TTL_SCHEMA));

        assertThat(result.transformedItem()).isNull();
    }

    @Test
    public void beforeWrite_withExistingTtlValue_returnsNoTransformation() {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("id", AttributeValue.builder().s("id-1").build());
        item.put("baseTimestamp", InstantAsStringAttributeConverter.create().transformFrom(Instant.parse("2024-01-01T00:00:00Z")));
        item.put("expiresAt", AttributeValue.builder().n("123").build());

        WriteModification result = extension.beforeWrite(defaultContext(item, TAGGED_TTL_SCHEMA));

        assertThat(result.transformedItem()).isNull();
    }

    @Test
    public void beforeWrite_withExistingTtlValue_doesNotCopyItemWhenNoTransformationIsNeeded() {
        Map<String, AttributeValue> item = mock(Map.class);
        when(item.containsKey("expiresAt")).thenReturn(true);
        when(item.get("expiresAt")).thenReturn(AttributeValue.builder().n("123").build());
        when(item.entrySet()).thenThrow(new AssertionError("No-op TTL paths should not iterate or copy the input item map"));

        WriteModification result = extension.beforeWrite(defaultContext(item, TAGGED_TTL_SCHEMA));

        assertThat(result.transformedItem()).isNull();
    }

    @Test
    public void beforeWrite_withoutBaseFieldValue_returnsNoTransformation() {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("id", AttributeValue.builder().s("id-1").build());

        WriteModification result = extension.beforeWrite(defaultContext(item, TAGGED_TTL_SCHEMA));

        assertThat(result.transformedItem()).isNull();
    }

    @Test
    public void beforeWrite_withBlankBaseFieldAndZeroDuration_returnsNoTransformation() {
        WriteModification result = beforeWriteWithCustomMetadata("ttl", "",
                                                                 Instant.parse("2024-01-01T00:00:00Z"),
                                                                 InstantAsStringAttributeConverter.create(), 0,
                                                                 ChronoUnit.SECONDS);

        assertThat(result.transformedItem()).isNull();
    }

    @Test
    public void beforeWrite_withZeroDurationAndPresentBaseField_writesBaseEpochSeconds() {
        Instant baseTime = Instant.parse("2024-01-01T00:00:00.123Z");
        long expectedTtl = baseTime.getEpochSecond();

        WriteModification result = beforeWriteWithCustomMetadata("expiresAt",
                                                                 "baseTimestamp",
                                                                 baseTime,
                                                                 InstantAsStringAttributeConverter.create(),
                                                                 0,
                                                                 ChronoUnit.SECONDS);

        assertThat(result.transformedItem()).containsEntry("expiresAt",
                                                           AttributeValue.builder().n(String.valueOf(expectedTtl)).build());
    }

    @Test
    public void beforeWrite_withTaggedSchema_computesTtlFromInstant() {
        Instant baseTime = Instant.parse("2024-01-01T00:00:00Z");
        long expectedTtl = baseTime.plus(5, ChronoUnit.MINUTES).getEpochSecond();

        Map<String, AttributeValue> item = new HashMap<>();
        item.put("id", AttributeValue.builder().s("id-1").build());
        item.put("baseTimestamp", InstantAsStringAttributeConverter.create().transformFrom(baseTime));

        WriteModification result = extension.beforeWrite(defaultContext(item, TAGGED_TTL_SCHEMA));

        assertThat(item).doesNotContainKey("expiresAt");
        assertThat(result.transformedItem()).isNotNull();
        assertThat(result.transformedItem()).containsEntry("expiresAt", AttributeValue.builder().n(String.valueOf(expectedTtl)).build());
    }

    @Test
    public void beforeWrite_computesTtlFromLocalDate() {
        LocalDate baseDate = LocalDate.of(2024, 2, 1);
        long expectedTtl = baseDate.atStartOfDay(ZoneOffset.UTC).plusDays(2).toEpochSecond();

        WriteModification result = beforeWriteWithCustomMetadata("ttl", "baseField", baseDate,
                                                                 LocalDateAttributeConverter.create(), 2, ChronoUnit.DAYS);

        assertThat(ttlFrom(result, "ttl")).isEqualTo(expectedTtl);
    }

    @Test
    public void beforeWrite_computesTtlFromLocalDateTime() {
        LocalDateTime baseDateTime = LocalDateTime.of(2024, 2, 1, 12, 30, 15);
        long expectedTtl = baseDateTime.plusHours(3).toEpochSecond(ZoneOffset.UTC);

        WriteModification result = beforeWriteWithCustomMetadata("ttl", "baseField", baseDateTime,
                                                                 LocalDateTimeAttributeConverter.create(), 3,
                                                                 ChronoUnit.HOURS);

        assertThat(ttlFrom(result, "ttl")).isEqualTo(expectedTtl);
    }

    @Test
    public void beforeWrite_rejectsLocalTimeBaseField() {
        assertThatThrownBy(() -> beforeWriteWithCustomMetadata("ttl", "baseField", LocalTime.of(10, 15, 30),
                                                               LocalTimeAttributeConverter.create(), 45,
                                                               ChronoUnit.MINUTES))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Unsupported base field type")
            .hasMessageContaining("ttl")
            .hasMessageContaining("baseField")
            .hasMessageContaining(LocalTime.class.getName());
    }

    @Test
    public void beforeWrite_computesTtlFromZonedDateTime() {
        ZonedDateTime baseDateTime = ZonedDateTime.of(2024, 2, 1, 12, 30, 15, 0, ZoneOffset.UTC);
        long expectedTtl = baseDateTime.plusSeconds(90).toEpochSecond();

        WriteModification result = beforeWriteWithCustomMetadata("ttl", "baseField", baseDateTime,
                                                                 ZonedDateTimeAsStringAttributeConverter.create(), 90,
                                                                 ChronoUnit.SECONDS);

        assertThat(ttlFrom(result, "ttl")).isEqualTo(expectedTtl);
    }

    @Test
    public void beforeWrite_computesTtlFromEpochSecondsLong() {
        long baseEpochSeconds = 1_707_123_456L;
        long expectedTtl = baseEpochSeconds + 120L;

        WriteModification result = beforeWriteWithCustomMetadata("ttl", "baseField", baseEpochSeconds,
                                                                 LongAttributeConverter.create(), 120,
                                                                 ChronoUnit.SECONDS);

        assertThat(ttlFrom(result, "ttl")).isEqualTo(expectedTtl);
    }

    @Test
    public void beforeWrite_computesTtlFromInstantWithMonths() {
        Instant baseTime = Instant.parse("2024-01-31T12:00:00Z");
        long expectedTtl = OffsetDateTime.ofInstant(baseTime, ZoneOffset.UTC).plusMonths(1).toEpochSecond();

        WriteModification result = beforeWriteWithCustomMetadata("ttl", "baseField", baseTime,
                                                                 InstantAsStringAttributeConverter.create(), 1,
                                                                 ChronoUnit.MONTHS);

        assertThat(ttlFrom(result, "ttl")).isEqualTo(expectedTtl);
    }

    @Test
    public void beforeWrite_computesTtlFromLongWithYears() {
        long baseEpochSeconds = Instant.parse("2024-01-01T00:00:00Z").getEpochSecond();
        long expectedTtl = OffsetDateTime.ofInstant(Instant.ofEpochSecond(baseEpochSeconds), ZoneOffset.UTC)
                                         .plusYears(2)
                                         .toEpochSecond();

        WriteModification result = beforeWriteWithCustomMetadata("ttl", "baseField", baseEpochSeconds,
                                                                 LongAttributeConverter.create(), 2,
                                                                 ChronoUnit.YEARS);

        assertThat(ttlFrom(result, "ttl")).isEqualTo(expectedTtl);
    }

    @Test
    public void beforeWrite_rejectsUnsupportedBaseFieldTypes() {
        assertThatThrownBy(() -> beforeWriteWithCustomMetadata("ttl", "baseField", "not-supported",
                                                               StringAttributeConverter.create(), 1,
                                                               ChronoUnit.DAYS))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Unsupported base field type")
            .hasMessageContaining("ttl")
            .hasMessageContaining("baseField")
            .hasMessageContaining(String.class.getName());
    }

    @Test
    public void beforeWrite_withEpochSecondOverflow_throwsIllegalArgumentExceptionNamingAttributes() {
        assertThatThrownBy(() -> beforeWriteWithCustomMetadata("ttl", "baseField", Long.MAX_VALUE,
                                                               LongAttributeConverter.create(), 1,
                                                               ChronoUnit.SECONDS))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Unable to compute TTL")
            .hasMessageContaining("ttl")
            .hasMessageContaining("baseField")
            .hasCauseInstanceOf(DateTimeException.class);
    }

    @Test
    public void beforeWrite_withDurationOverflow_throwsIllegalArgumentExceptionNamingAttributes() {
        long baseEpochSeconds = Instant.parse("2024-01-01T00:00:00Z").getEpochSecond();

        assertThatThrownBy(() -> beforeWriteWithCustomMetadata("ttl", "baseField", baseEpochSeconds,
                                                               LongAttributeConverter.create(), Long.MAX_VALUE,
                                                               ChronoUnit.DAYS))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Unable to compute TTL")
            .hasMessageContaining("ttl")
            .hasMessageContaining("baseField")
            .hasCauseInstanceOf(ArithmeticException.class);
    }

    @Test
    public void timeToLiveAttributeTag_validateType_acceptsLong() {
        StaticAttributeTag ttlTag = timeToLiveAttribute("baseTimestamp", 10, ChronoUnit.SECONDS);

        ttlTag.validateType("expiresAt", EnhancedType.of(Long.class), AttributeValueType.N);
    }

    @Test
    public void timeToLiveAttributeTag_validateType_rejectsPrimitiveLong() {
        StaticAttributeTag ttlTag = timeToLiveAttribute("baseTimestamp", 10, ChronoUnit.SECONDS);

        assertThatThrownBy(() -> ttlTag.validateType("expiresAt", EnhancedType.of(long.class), AttributeValueType.N))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Attribute 'expiresAt'")
            .hasMessageContaining("Only boxed Long is supported");
    }

    @Test
    public void timeToLiveAttributeTag_validateType_rejectsNonLongTypes() {
        StaticAttributeTag ttlTag = timeToLiveAttribute("baseTimestamp", 10, ChronoUnit.SECONDS);

        assertThatThrownBy(() -> ttlTag.validateType("expiresAt", EnhancedType.of(String.class), AttributeValueType.S))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Attribute 'expiresAt'")
            .hasMessageContaining("Only boxed Long is supported");
    }

    @Test
    public void timeToLiveAttributeTag_validateType_rejectsInteger() {
        StaticAttributeTag ttlTag = timeToLiveAttribute("baseTimestamp", 10, ChronoUnit.SECONDS);

        assertThatThrownBy(() -> ttlTag.validateType("expiresAt", EnhancedType.of(Integer.class), AttributeValueType.N))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Only boxed Long is supported");

        assertThatThrownBy(() -> ttlTag.validateType("expiresAt", EnhancedType.of(int.class), AttributeValueType.N))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Only boxed Long is supported");
    }

    @Test
    public void timeToLiveAttributeTag_validateType_rejectsNonNumericAttributeValueType() {
        StaticAttributeTag ttlTag = timeToLiveAttribute("baseTimestamp", 10, ChronoUnit.SECONDS);

        assertThatThrownBy(() -> ttlTag.validateType("expiresAt", EnhancedType.of(Long.class), AttributeValueType.S))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Attribute 'expiresAt'")
            .hasMessageContaining("Only type 'N' is supported");
    }

    @Test
    public void staticTableSchema_withPrimitiveLongTtlAttribute_rejectsSchema() {
        assertThatThrownBy(() -> StaticTableSchema.builder(PrimitiveLongTtlItem.class)
                                                  .newItemSupplier(PrimitiveLongTtlItem::new)
                                                  .addAttribute(String.class, a -> a.name("id")
                                                                                    .getter(PrimitiveLongTtlItem::getId)
                                                                                    .setter(PrimitiveLongTtlItem::setId)
                                                                                    .tags(primaryPartitionKey()))
                                                  .addAttribute(Instant.class, a -> a.name("baseTimestamp")
                                                                                     .getter(PrimitiveLongTtlItem::getBaseTimestamp)
                                                                                     .setter(PrimitiveLongTtlItem::setBaseTimestamp))
                                                  .addAttribute(long.class, a -> a.name("expiresAt")
                                                                                  .getter(PrimitiveLongTtlItem::getExpiresAt)
                                                                                  .setter(PrimitiveLongTtlItem::setExpiresAt)
                                                                                  .tags(timeToLiveAttribute("baseTimestamp",
                                                                                                            10,
                                                                                                            ChronoUnit.SECONDS)))
                                                  .build())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Attribute 'expiresAt'")
            .hasMessageContaining("Only boxed Long is supported");
    }

    @Test
    public void timeToLiveAttributeTag_validateType_rejectsNullArguments() {
        StaticAttributeTag ttlTag = timeToLiveAttribute("baseTimestamp", 10, ChronoUnit.SECONDS);

        assertThatThrownBy(() -> ttlTag.validateType("expiresAt", null, AttributeValueType.N))
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("type is null");

        EnhancedType<?> typeWithNullRawClass = mock(EnhancedType.class);
        when(typeWithNullRawClass.rawClass()).thenReturn(null);

        assertThatThrownBy(() -> ttlTag.validateType("expiresAt", typeWithNullRawClass, AttributeValueType.N))
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("rawClass is null");

        assertThatThrownBy(() -> ttlTag.validateType("expiresAt", EnhancedType.of(Long.class), null))
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("attributeValueType is null");
    }

    @Test
    public void timeToLiveAttributeTag_modifyMetadata_storesTtlConfiguration() {
        StaticAttributeTag ttlTag = timeToLiveAttribute("baseTimestamp", 7, ChronoUnit.HOURS);
        StaticTableMetadata.Builder metadataBuilder = StaticTableMetadata.builder();

        ttlTag.modifyMetadata("expiresAt", AttributeValueType.N).accept(metadataBuilder);

        TimeToLiveAttributeMetadata metadata = metadataBuilder.build()
                                                              .customMetadataObject(TimeToLiveAttributeMetadata.CUSTOM_METADATA_KEY,
                                                                                    TimeToLiveAttributeMetadata.class)
                                                              .orElseThrow(IllegalStateException::new);

        assertThat(metadata.attributeName()).isEqualTo("expiresAt");
        assertThat(metadata.baseField()).isEqualTo("baseTimestamp");
        assertThat(metadata.duration()).isEqualTo(7L);
        assertThat(metadata.unit()).isEqualTo(ChronoUnit.HOURS);
        assertThat(metadata.writeMode()).isEqualTo(TtlWriteMode.RECOMPUTE_WHEN_UNSET);
    }

    @Test
    public void timeToLiveAttributeTag_modifyMetadata_storesIfNotExistsWriteMode() {
        StaticAttributeTag ttlTag = timeToLiveAttribute("baseTimestamp", 7, ChronoUnit.HOURS, TtlWriteMode.UPDATE_IF_NOT_EXISTS);
        StaticTableMetadata.Builder metadataBuilder = StaticTableMetadata.builder();

        ttlTag.modifyMetadata("expiresAt", AttributeValueType.N).accept(metadataBuilder);

        TimeToLiveAttributeMetadata metadata = metadataBuilder.build()
                                                              .customMetadataObject(TimeToLiveAttributeMetadata.CUSTOM_METADATA_KEY,
                                                                                    TimeToLiveAttributeMetadata.class)
                                                              .orElseThrow(IllegalStateException::new);

        assertThat(metadata.writeMode()).isEqualTo(TtlWriteMode.UPDATE_IF_NOT_EXISTS);
    }

    @Test
    public void beforeWrite_alwaysMode_update_recomputesWhenTtlAbsentAndBasePresent() {
        Instant baseTime = Instant.parse("2024-01-01T00:00:00Z");
        long expectedTtl = baseTime.plus(5, ChronoUnit.MINUTES).getEpochSecond();

        Map<String, AttributeValue> item = new HashMap<>();
        item.put("id", AttributeValue.builder().s("id-1").build());
        item.put("baseTimestamp", InstantAsStringAttributeConverter.create().transformFrom(baseTime));

        WriteModification result = extension.beforeWrite(defaultContext(item, TAGGED_TTL_SCHEMA, OperationName.UPDATE_ITEM));

        assertThat(result.updateExpression()).isNull();
        assertThat(result.transformedItem()).containsEntry("expiresAt",
                                                           AttributeValue.builder().n(String.valueOf(expectedTtl)).build());
    }

    @Test
    public void beforeWrite_ifNotExistsMode_update_emitsIfNotExistsExpression() {
        Instant baseTime = Instant.parse("2024-01-01T00:00:00Z");
        long expectedTtl = baseTime.plus(5, ChronoUnit.MINUTES).getEpochSecond();

        WriteModification result = beforeWriteWithCustomMetadata("expiresAt",
                                                                 "baseTimestamp",
                                                                 baseTime,
                                                                 InstantAsStringAttributeConverter.create(),
                                                                 5,
                                                                 ChronoUnit.MINUTES,
                                                                 TtlWriteMode.UPDATE_IF_NOT_EXISTS,
                                                                 OperationName.UPDATE_ITEM);

        assertThat(result.transformedItem()).isNull();
        assertThat(result.updateExpression()).isNotNull();
        assertThat(result.updateExpression().setActions()).hasSize(1);
        assertThat(result.updateExpression().setActions().get(0).value()).contains("if_not_exists");
        assertThat(result.updateExpression().setActions().get(0).expressionValues().values())
            .contains(AttributeValue.builder().n(String.valueOf(expectedTtl)).build());
    }

    @Test
    public void timeToLiveAttributeTag_rejectsNullWriteMode() {
        assertThatThrownBy(() -> timeToLiveAttribute("baseTimestamp", 5, ChronoUnit.MINUTES, null))
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("writeMode");
    }

    @Test
    public void timeToLiveAttributeTag_rejectsNullUnit() {
        assertThatThrownBy(() -> timeToLiveAttribute("baseTimestamp", 5, null, TtlWriteMode.RECOMPUTE_WHEN_UNSET))
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("unit");
    }

    @Test
    public void beforeWrite_ifNotExistsMode_put_writesTtlToTransformedItem() {
        Instant baseTime = Instant.parse("2024-01-01T00:00:00Z");
        long expectedTtl = baseTime.plus(5, ChronoUnit.MINUTES).getEpochSecond();

        WriteModification result = beforeWriteWithCustomMetadata("expiresAt",
                                                                 "baseTimestamp",
                                                                 baseTime,
                                                                 InstantAsStringAttributeConverter.create(),
                                                                 5,
                                                                 ChronoUnit.MINUTES,
                                                                 TtlWriteMode.UPDATE_IF_NOT_EXISTS,
                                                                 OperationName.PUT_ITEM);

        assertThat(result.updateExpression()).isNull();
        assertThat(result.transformedItem()).containsEntry("expiresAt",
                                                           AttributeValue.builder().n(String.valueOf(expectedTtl)).build());
    }

    @Test
    public void beforeWrite_withNullTtlAndUsableBase_recomputesForBothModes() {
        Instant baseTime = Instant.parse("2024-01-01T00:00:00Z");
        long expectedTtl = baseTime.plus(5, ChronoUnit.MINUTES).getEpochSecond();
        AttributeValue expectedTtlValue = AttributeValue.builder().n(String.valueOf(expectedTtl)).build();
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("id", AttributeValue.builder().s("id-1").build());
        item.put("baseTimestamp", InstantAsStringAttributeConverter.create().transformFrom(baseTime));
        item.put("expiresAt", AttributeValue.builder().nul(true).build());

        WriteModification alwaysPut = beforeWriteWithItemMap(item,
                                                             "expiresAt",
                                                             "baseTimestamp",
                                                             InstantAsStringAttributeConverter.create(),
                                                             5,
                                                             ChronoUnit.MINUTES,
                                                             TtlWriteMode.RECOMPUTE_WHEN_UNSET,
                                                             OperationName.PUT_ITEM);
        assertThat(alwaysPut.updateExpression()).isNull();
        assertThat(alwaysPut.transformedItem()).containsEntry("expiresAt", expectedTtlValue);

        WriteModification alwaysUpdate = beforeWriteWithItemMap(item,
                                                                "expiresAt",
                                                                "baseTimestamp",
                                                                InstantAsStringAttributeConverter.create(),
                                                                5,
                                                                ChronoUnit.MINUTES,
                                                                TtlWriteMode.RECOMPUTE_WHEN_UNSET,
                                                                OperationName.UPDATE_ITEM);
        assertThat(alwaysUpdate.updateExpression()).isNull();
        assertThat(alwaysUpdate.transformedItem()).containsEntry("expiresAt", expectedTtlValue);

        WriteModification ifNotExistsPut = beforeWriteWithItemMap(item,
                                                                  "expiresAt",
                                                                  "baseTimestamp",
                                                                  InstantAsStringAttributeConverter.create(),
                                                                  5,
                                                                  ChronoUnit.MINUTES,
                                                                  TtlWriteMode.UPDATE_IF_NOT_EXISTS,
                                                                  OperationName.PUT_ITEM);
        assertThat(ifNotExistsPut.updateExpression()).isNull();
        assertThat(ifNotExistsPut.transformedItem()).containsEntry("expiresAt", expectedTtlValue);

        WriteModification ifNotExistsUpdate = beforeWriteWithItemMap(item,
                                                                     "expiresAt",
                                                                     "baseTimestamp",
                                                                     InstantAsStringAttributeConverter.create(),
                                                                     5,
                                                                     ChronoUnit.MINUTES,
                                                                     TtlWriteMode.UPDATE_IF_NOT_EXISTS,
                                                                     OperationName.UPDATE_ITEM);
        assertThat(ifNotExistsUpdate.updateExpression()).isNotNull();
        assertThat(ifNotExistsUpdate.updateExpression().setActions()).hasSize(1);
        assertThat(ifNotExistsUpdate.updateExpression().setActions().get(0).value()).contains("if_not_exists");
        assertThat(ifNotExistsUpdate.transformedItem()).isNotNull();
        assertThat(ifNotExistsUpdate.transformedItem()).doesNotContainKey("expiresAt");
    }

    @Test
    public void beforeWrite_withNullTtlAndUnusableBase_stripsNullTtlForBothModes() {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("id", AttributeValue.builder().s("id-1").build());
        item.put("baseTimestamp", AttributeValue.builder().nul(true).build());
        item.put("expiresAt", AttributeValue.builder().nul(true).build());

        for (TtlWriteMode mode : TtlWriteMode.values()) {
            for (OperationName operationName : new OperationName[] {OperationName.PUT_ITEM, OperationName.UPDATE_ITEM}) {
                WriteModification result = beforeWriteWithItemMap(item,
                                                                  "expiresAt",
                                                                  "baseTimestamp",
                                                                  InstantAsStringAttributeConverter.create(),
                                                                  5,
                                                                  ChronoUnit.MINUTES,
                                                                  mode,
                                                                  operationName);
                assertThat(result.updateExpression())
                    .withFailMessage("Expected no update expression for mode=%s op=%s", mode, operationName)
                    .isNull();
                assertThat(result.transformedItem())
                    .withFailMessage("Expected TTL NULL to be stripped for mode=%s op=%s", mode, operationName)
                    .isNotNull()
                    .doesNotContainKey("expiresAt")
                    .containsKey("id");
            }
        }
    }

    @Test
    public void beforeWrite_withNullBaseAttributeValue_returnsNoTransformation_forBothModes() {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("id", AttributeValue.builder().s("id-1").build());
        item.put("baseTimestamp", AttributeValue.builder().nul(true).build());

        for (TtlWriteMode mode : TtlWriteMode.values()) {
            for (OperationName operationName : new OperationName[] {OperationName.PUT_ITEM, OperationName.UPDATE_ITEM}) {
                WriteModification result = beforeWriteWithItemMap(item,
                                                                  "expiresAt",
                                                                  "baseTimestamp",
                                                                  InstantAsStringAttributeConverter.create(),
                                                                  5,
                                                                  ChronoUnit.MINUTES,
                                                                  mode,
                                                                  operationName);
                assertThat(result.transformedItem())
                    .withFailMessage("Expected no transform for mode=%s op=%s", mode, operationName)
                    .isNull();
                assertThat(result.updateExpression()).isNull();
            }
        }
    }

    @Test
    public void beforeWrite_manualNonNullTtl_returnsNoTransformation_forBothModesAndOperations() {
        Instant baseTime = Instant.parse("2024-01-01T00:00:00Z");
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("id", AttributeValue.builder().s("id-1").build());
        item.put("baseTimestamp", InstantAsStringAttributeConverter.create().transformFrom(baseTime));
        item.put("expiresAt", AttributeValue.builder().n("999").build());

        for (TtlWriteMode mode : TtlWriteMode.values()) {
            for (OperationName operationName : new OperationName[] {OperationName.PUT_ITEM, OperationName.UPDATE_ITEM}) {
                WriteModification result = beforeWriteWithItemMap(item,
                                                                  "expiresAt",
                                                                  "baseTimestamp",
                                                                  InstantAsStringAttributeConverter.create(),
                                                                  5,
                                                                  ChronoUnit.MINUTES,
                                                                  mode,
                                                                  operationName);
                assertThat(result.transformedItem()).isNull();
                assertThat(result.updateExpression()).isNull();
            }
        }
    }

    @Test
    public void beforeWrite_ttlAbsentAndBaseAbsent_returnsNoTransformation_forBothModes() {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("id", AttributeValue.builder().s("id-1").build());

        for (TtlWriteMode mode : TtlWriteMode.values()) {
            WriteModification result = beforeWriteWithItemMap(item,
                                                              "expiresAt",
                                                              "baseTimestamp",
                                                              InstantAsStringAttributeConverter.create(),
                                                              5,
                                                              ChronoUnit.MINUTES,
                                                              mode,
                                                              OperationName.UPDATE_ITEM);
            assertThat(result.transformedItem()).isNull();
            assertThat(result.updateExpression()).isNull();
        }
    }

    @Test
    public void resolveExtensions_duplicateTimeToLiveExtension_keepsFirstAndEmitsSingleIfNotExistsAction() {
        Instant baseTime = Instant.parse("2024-01-01T00:00:00Z");
        long expectedTtl = baseTime.plus(5, ChronoUnit.MINUTES).getEpochSecond();
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("id", AttributeValue.builder().s("id-1").build());
        item.put("baseTimestamp", InstantAsStringAttributeConverter.create().transformFrom(baseTime));

        List<DynamoDbEnhancedClientExtension> extensions = Arrays.asList(
            TimeToLiveExtension.create(),
            TimeToLiveExtension.create());
        DynamoDbEnhancedClientExtension resolved = ExtensionResolver.resolveExtensions(extensions);

        WriteModification result =
            resolved.beforeWrite(defaultContext(item, TAGGED_TTL_IF_NOT_EXISTS_SCHEMA, OperationName.UPDATE_ITEM));

        assertThat(resolved).isInstanceOf(TimeToLiveExtension.class);
        assertThat(result.transformedItem()).isNull();
        assertThat(result.updateExpression()).isNotNull();
        assertThat(result.updateExpression().setActions()).hasSize(1);
        assertThat(result.updateExpression().setActions().get(0).value()).contains("if_not_exists");
        assertThat(result.updateExpression().setActions().get(0).expressionValues().values())
            .contains(AttributeValue.builder().n(String.valueOf(expectedTtl)).build());
    }

    @Test
    public void resolveExtensions_nestedChainExtensionWithTimeToLive_doesNotCollapseNestedDuplicate() {
        DynamoDbEnhancedClientExtension resolved = ExtensionResolver.resolveExtensions(Arrays.asList(
            ChainExtension.create(TimeToLiveExtension.create()),
            TimeToLiveExtension.create()));

        assertThat(resolved).isInstanceOf(ChainExtension.class);
        assertThat(((ChainExtension) resolved).extensions()).hasSize(2);
    }

    @Test
    public void beforeWrite_unsupportedOperationName_returnsNoTransformation() {
        Instant baseTime = Instant.parse("2024-01-01T00:00:00Z");
        WriteModification result = beforeWriteWithCustomMetadata("expiresAt",
                                                                 "baseTimestamp",
                                                                 baseTime,
                                                                 InstantAsStringAttributeConverter.create(),
                                                                 5,
                                                                 ChronoUnit.MINUTES,
                                                                 TtlWriteMode.RECOMPUTE_WHEN_UNSET,
                                                                 OperationName.BATCH_WRITE_ITEM);

        assertThat(result.transformedItem()).isNull();
        assertThat(result.updateExpression()).isNull();
    }

    @Test
    public void beforeWrite_missingBaseFieldConverter_throwsDescriptiveException() {
        Instant baseTime = Instant.parse("2024-01-01T00:00:00Z");
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("baseTimestamp", InstantAsStringAttributeConverter.create().transformFrom(baseTime));

        TimeToLiveAttributeMetadata metadata =
            TimeToLiveAttributeMetadata.create("expiresAt", "baseTimestamp", 5, ChronoUnit.MINUTES, TtlWriteMode.RECOMPUTE_WHEN_UNSET);

        TableMetadata tableMetadata = mock(TableMetadata.class);
        when(tableMetadata.customMetadataObject(TimeToLiveAttributeMetadata.CUSTOM_METADATA_KEY,
                                                TimeToLiveAttributeMetadata.class))
            .thenReturn(Optional.of(metadata));

        TableSchema tableSchema = mock(TableSchema.class);
        when(tableSchema.converterForAttribute("baseTimestamp")).thenReturn(null);

        DynamoDbExtensionContext.BeforeWrite context = mock(DynamoDbExtensionContext.BeforeWrite.class);
        when(context.items()).thenReturn(item);
        when(context.tableMetadata()).thenReturn(tableMetadata);
        when(context.tableSchema()).thenReturn(tableSchema);
        when(context.operationName()).thenReturn(OperationName.PUT_ITEM);

        assertThatThrownBy(() -> extension.beforeWrite(context))
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("baseField")
            .hasMessageContaining("baseTimestamp");
    }

    @Test
    public void timeToLiveAttributeTag_modifyMetadata_rejectsNegativeDuration() {
        StaticAttributeTag ttlTag = timeToLiveAttribute("baseTimestamp", -1, ChronoUnit.DAYS);

        assertThatThrownBy(() -> ttlTag.modifyMetadata("expiresAt", AttributeValueType.N)
                                       .accept(StaticTableMetadata.builder()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("duration must not be negative");
    }

    @Test
    public void timeToLiveAttributeTag_modifyMetadata_rejectsBlankBaseFieldWhenDurationPositive() {
        StaticAttributeTag ttlTag = timeToLiveAttribute("", 30, ChronoUnit.DAYS);

        assertThatThrownBy(() -> ttlTag.modifyMetadata("expiresAt", AttributeValueType.N)
                                       .accept(StaticTableMetadata.builder()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("baseField must be set when duration is greater than 0");
    }

    @Test
    public void timeToLiveAttributeTag_modifyMetadata_rejectsDuplicateTtlAttributesOnSameBuilder() {
        StaticAttributeTag first = timeToLiveAttribute("baseTimestamp", 1, ChronoUnit.DAYS);
        StaticAttributeTag second = timeToLiveAttribute("baseTimestamp", 2, ChronoUnit.DAYS);
        StaticTableMetadata.Builder metadataBuilder = StaticTableMetadata.builder();

        first.modifyMetadata("expiresAt1", AttributeValueType.N).accept(metadataBuilder);

        assertThatThrownBy(() -> second.modifyMetadata("expiresAt2", AttributeValueType.N).accept(metadataBuilder))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("at most one Time-To-Live attribute")
            .hasMessageContaining("expiresAt1")
            .hasMessageContaining("expiresAt2");
    }

    @Test
    public void staticTableSchema_rejectsDuplicateTtlAttributes() {
        assertThatThrownBy(() -> StaticTableSchema.builder(TaggedTtlItem.class)
                                                  .newItemSupplier(TaggedTtlItem::new)
                                                  .addAttribute(String.class, a -> a.name("id")
                                                                                    .getter(TaggedTtlItem::getId)
                                                                                    .setter(TaggedTtlItem::setId)
                                                                                    .tags(primaryPartitionKey()))
                                                  .addAttribute(Long.class, a -> a.name("ttl1")
                                                                                  .getter(TaggedTtlItem::getExpiresAt)
                                                                                  .setter(TaggedTtlItem::setExpiresAt)
                                                                                  .tags(timeToLiveAttribute("id", 1, ChronoUnit.DAYS)))
                                                  .addAttribute(Long.class, a -> a.name("ttl2")
                                                                                  .getter(TaggedTtlItem::getExpiresAt)
                                                                                  .setter(TaggedTtlItem::setExpiresAt)
                                                                                  .tags(timeToLiveAttribute("id", 2, ChronoUnit.DAYS)))
                                                  .build())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("at most one Time-To-Live attribute")
            .hasMessageContaining("ttl1")
            .hasMessageContaining("ttl2");
    }

    private <T> WriteModification beforeWriteWithCustomMetadata(String ttlAttributeName,
                                                                String baseFieldName,
                                                                T baseFieldValue,
                                                                AttributeConverter<T> converter,
                                                                long duration,
                                                                ChronoUnit unit) {
        return beforeWriteWithCustomMetadata(ttlAttributeName, baseFieldName, baseFieldValue, converter, duration, unit,
                                             TtlWriteMode.RECOMPUTE_WHEN_UNSET, OperationName.PUT_ITEM);
    }

    private <T> WriteModification beforeWriteWithCustomMetadata(String ttlAttributeName,
                                                                String baseFieldName,
                                                                T baseFieldValue,
                                                                AttributeConverter<T> converter,
                                                                long duration,
                                                                ChronoUnit unit,
                                                                TtlWriteMode writeMode,
                                                                OperationName operationName) {
        return beforeWriteWithMetadata(
            TimeToLiveAttributeMetadata.create(ttlAttributeName, baseFieldName, duration, unit, writeMode),
            baseFieldName,
            baseFieldValue,
            converter,
            operationName);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private <T> WriteModification beforeWriteWithMetadata(TimeToLiveAttributeMetadata customMetadata,
                                                          String baseFieldName,
                                                          T baseFieldValue,
                                                          AttributeConverter<T> converter) {
        return beforeWriteWithMetadata(customMetadata, baseFieldName, baseFieldValue, converter, OperationName.PUT_ITEM);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private <T> WriteModification beforeWriteWithMetadata(TimeToLiveAttributeMetadata customMetadata,
                                                          String baseFieldName,
                                                          T baseFieldValue,
                                                          AttributeConverter<T> converter,
                                                          OperationName operationName) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(baseFieldName, converter.transformFrom(baseFieldValue));
        return beforeWriteWithItemMap(item, customMetadata, baseFieldName, converter, operationName);
    }

    private <T> WriteModification beforeWriteWithItemMap(Map<String, AttributeValue> item,
                                                         String ttlAttributeName,
                                                         String baseFieldName,
                                                         AttributeConverter<T> converter,
                                                         long duration,
                                                         ChronoUnit unit,
                                                         TtlWriteMode writeMode,
                                                         OperationName operationName) {
        return beforeWriteWithItemMap(
            item,
            TimeToLiveAttributeMetadata.create(ttlAttributeName, baseFieldName, duration, unit, writeMode),
            baseFieldName,
            converter,
            operationName);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private <T> WriteModification beforeWriteWithItemMap(Map<String, AttributeValue> item,
                                                         TimeToLiveAttributeMetadata customMetadata,
                                                         String baseFieldName,
                                                         AttributeConverter<T> converter,
                                                         OperationName operationName) {
        TableMetadata tableMetadata = mock(TableMetadata.class);
        when(tableMetadata.customMetadataObject(TimeToLiveAttributeMetadata.CUSTOM_METADATA_KEY,
                                                TimeToLiveAttributeMetadata.class))
            .thenReturn(Optional.of(customMetadata));

        TableSchema tableSchema = mock(TableSchema.class);
        when(tableSchema.converterForAttribute(baseFieldName)).thenReturn(converter);

        DynamoDbExtensionContext.BeforeWrite context = mock(DynamoDbExtensionContext.BeforeWrite.class);
        when(context.items()).thenReturn(item);
        when(context.tableMetadata()).thenReturn(tableMetadata);
        when(context.tableSchema()).thenReturn(tableSchema);
        when(context.operationName()).thenReturn(operationName);

        return extension.beforeWrite(context);
    }

    private long ttlFrom(WriteModification result, String attributeName) {
        assertThat(result.transformedItem()).isNotNull().containsKey(attributeName);
        return Long.parseLong(result.transformedItem().get(attributeName).n());
    }

    private DynamoDbExtensionContext.BeforeWrite defaultContext(Map<String, AttributeValue> item, TableSchema<?> tableSchema) {
        return defaultContext(item, tableSchema, OperationName.PUT_ITEM);
    }

    private DynamoDbExtensionContext.BeforeWrite defaultContext(Map<String, AttributeValue> item,
                                                                TableSchema<?> tableSchema,
                                                                OperationName operationName) {
        return DefaultDynamoDbExtensionContext.builder()
                                              .items(item)
                                              .tableSchema(tableSchema)
                                              .tableMetadata(tableSchema.tableMetadata())
                                              .operationName(operationName)
                                              .operationContext(PRIMARY_CONTEXT)
                                              .build();
    }

    private static final class TaggedTtlItem {
        private String id;
        private Instant baseTimestamp;
        private Long expiresAt;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public Instant getBaseTimestamp() {
            return baseTimestamp;
        }

        public void setBaseTimestamp(Instant baseTimestamp) {
            this.baseTimestamp = baseTimestamp;
        }

        public Long getExpiresAt() {
            return expiresAt;
        }

        public void setExpiresAt(Long expiresAt) {
            this.expiresAt = expiresAt;
        }
    }

    private static final class PrimitiveLongTtlItem {
        private String id;
        private Instant baseTimestamp;
        private long expiresAt;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public Instant getBaseTimestamp() {
            return baseTimestamp;
        }

        public void setBaseTimestamp(Instant baseTimestamp) {
            this.baseTimestamp = baseTimestamp;
        }

        public long getExpiresAt() {
            return expiresAt;
        }

        public void setExpiresAt(long expiresAt) {
            this.expiresAt = expiresAt;
        }
    }

    private static final class NoTtlItem {
        private String id;
        private Instant baseTimestamp;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public Instant getBaseTimestamp() {
            return baseTimestamp;
        }

        public void setBaseTimestamp(Instant baseTimestamp) {
            this.baseTimestamp = baseTimestamp;
        }
    }
}
