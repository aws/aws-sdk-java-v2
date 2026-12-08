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

package software.amazon.awssdk.enhanced.dynamodb.internal.extensions;

import java.time.temporal.ChronoUnit;
import java.util.Optional;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.enhanced.dynamodb.TableMetadata;
import software.amazon.awssdk.utils.StringUtils;
import software.amazon.awssdk.utils.Validate;

/**
 * Internal representation of Time-To-Live attribute configuration stored in table metadata.
 * Using a dedicated (non-{@link java.util.Map}) type ensures a second TTL attribute fails loudly
 * when schema metadata is merged, instead of silently merging map entries.
 */
@SdkInternalApi
public final class TimeToLiveAttributeMetadata {
    public static final String CUSTOM_METADATA_KEY = "TimeToLiveExtension:TimeToLiveAttribute";

    private final String attributeName;
    private final String baseField;
    private final long duration;
    private final ChronoUnit unit;

    private TimeToLiveAttributeMetadata(String attributeName, String baseField, long duration, ChronoUnit unit) {
        this.attributeName = attributeName;
        this.baseField = baseField;
        this.duration = duration;
        this.unit = unit;
    }

    public static TimeToLiveAttributeMetadata create(String attributeName, String baseField, long duration, ChronoUnit unit) {
        Validate.paramNotNull(attributeName, "attributeName");
        Validate.paramNotNull(unit, "unit");
        Validate.isTrue(duration >= 0, "duration must not be negative");
        if (duration > 0) {
            Validate.isTrue(StringUtils.isNotBlank(baseField),
                            "baseField must be set when duration is greater than 0");
        }
        return new TimeToLiveAttributeMetadata(attributeName, baseField == null ? "" : baseField, duration, unit);
    }

    public static Optional<TimeToLiveAttributeMetadata> find(TableMetadata tableMetadata) {
        return tableMetadata.customMetadataObject(CUSTOM_METADATA_KEY, TimeToLiveAttributeMetadata.class);
    }

    public static TimeToLiveAttributeMetadata require(TableMetadata tableMetadata) {
        return find(tableMetadata).orElseThrow(() -> new IllegalArgumentException(
            "No TTL attribute is configured in the table schema. "
            + "Use @DynamoDbTimeToLiveAttribute on a Long attribute (or AttributeTags.timeToLiveAttribute(...)) "
            + "to designate the TTL attribute."));
    }

    public static <T> T validateMetadataValue(Object metadataObject, String description, Class<T> expectedType) {
        Object value = Validate.notNull(metadataObject, "Custom TTL metadata is missing required value '%s'.", description);

        if (!expectedType.isInstance(value)) {
            throw new IllegalArgumentException(String.format("Custom TTL metadata '%s' must be of type %s, but was %s.",
                                                             description, expectedType.getName(),
                                                             value.getClass().getName()));
        }

        return expectedType.cast(value);
    }

    public String attributeName() {
        return attributeName;
    }

    public String baseField() {
        return baseField;
    }

    public long duration() {
        return duration;
    }

    public ChronoUnit unit() {
        return unit;
    }
}
