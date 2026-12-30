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

package software.amazon.awssdk.enhanced.dynamodb.functionaltests;

import static software.amazon.awssdk.enhanced.dynamodb.extensions.VersionedRecordExtension.AttributeTags.versionAttribute;
import static software.amazon.awssdk.enhanced.dynamodb.mapper.StaticAttributeTags.primaryPartitionKey;
import static software.amazon.awssdk.enhanced.dynamodb.mapper.StaticAttributeTags.primarySortKey;
import static software.amazon.awssdk.enhanced.dynamodb.mapper.StaticAttributeTags.secondaryPartitionKey;
import static software.amazon.awssdk.enhanced.dynamodb.mapper.StaticAttributeTags.secondarySortKey;

import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.VersionedRecord;
import software.amazon.awssdk.enhanced.dynamodb.mapper.StaticTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.Record;

/**
 * Shared static schemas for optimistic-locking CRUD functional tests (sync and async).
 */
final class OptimisticLockingCrudSchemas {

    private OptimisticLockingCrudSchemas() {
    }

    static TableSchema<Record> nonVersioned() {
        return StaticTableSchema.builder(Record.class)
                                .newItemSupplier(Record::new)
                                .addAttribute(String.class,
                                              a -> a.name("id")
                                                    .getter(Record::getId)
                                                    .setter(Record::setId)
                                                    .tags(primaryPartitionKey(), secondaryPartitionKey("index1")))
                                .addAttribute(Integer.class,
                                              a -> a.name("sort")
                                                    .getter(Record::getSort)
                                                    .setter(Record::setSort)
                                                    .tags(primarySortKey(), secondarySortKey("index1")))
                                .addAttribute(Integer.class,
                                              a -> a.name("value")
                                                    .getter(Record::getValue)
                                                    .setter(Record::setValue))
                                .addAttribute(String.class,
                                              a -> a.name("gsi_id")
                                                    .getter(Record::getGsiId)
                                                    .setter(Record::setGsiId)
                                                    .tags(secondaryPartitionKey("gsi_keys_only")))
                                .addAttribute(Integer.class,
                                              a -> a.name("gsi_sort")
                                                    .getter(Record::getGsiSort)
                                                    .setter(Record::setGsiSort)
                                                    .tags(secondarySortKey("gsi_keys_only")))
                                .addAttribute(String.class,
                                              a -> a.name("stringAttribute")
                                                    .getter(Record::getStringAttribute)
                                                    .setter(Record::setStringAttribute))
                                .build();
    }

    /**
     * Builds a {@link VersionedRecord} schema; {@code useVersionOnDelete} toggles delete-time locking only.
     */
    static TableSchema<VersionedRecord> versioned(boolean useVersionOnDelete) {
        return StaticTableSchema.builder(VersionedRecord.class)
                                .newItemSupplier(VersionedRecord::new)
                                .addAttribute(String.class,
                                              a -> a.name("id")
                                                    .getter(VersionedRecord::getId)
                                                    .setter(VersionedRecord::setId)
                                                    .tags(primaryPartitionKey(), secondaryPartitionKey("index1")))
                                .addAttribute(Integer.class,
                                              a -> a.name("sort")
                                                    .getter(VersionedRecord::getSort)
                                                    .setter(VersionedRecord::setSort)
                                                    .tags(primarySortKey(), secondarySortKey("index1")))
                                .addAttribute(Integer.class,
                                              a -> a.name("value")
                                                    .getter(VersionedRecord::getValue)
                                                    .setter(VersionedRecord::setValue))
                                .addAttribute(String.class,
                                              a -> a.name("gsi_id")
                                                    .getter(VersionedRecord::getGsiId)
                                                    .setter(VersionedRecord::setGsiId)
                                                    .tags(secondaryPartitionKey("gsi_keys_only")))
                                .addAttribute(Integer.class,
                                              a -> a.name("gsi_sort")
                                                    .getter(VersionedRecord::getGsiSort)
                                                    .setter(VersionedRecord::setGsiSort)
                                                    .tags(secondarySortKey("gsi_keys_only")))
                                .addAttribute(String.class,
                                              a -> a.name("stringAttribute")
                                                    .getter(VersionedRecord::getStringAttribute)
                                                    .setter(VersionedRecord::setStringAttribute))
                                .addAttribute(Integer.class,
                                              a -> a.name("version")
                                                    .getter(VersionedRecord::getVersion)
                                                    .setter(VersionedRecord::setVersion)
                                                    .tags(useVersionOnDelete ? versionAttribute(null, null, true)
                                                                            : versionAttribute()))
                                .build();
    }
}
