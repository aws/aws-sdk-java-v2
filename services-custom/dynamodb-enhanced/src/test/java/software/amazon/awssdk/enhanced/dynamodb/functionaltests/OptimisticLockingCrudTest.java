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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static software.amazon.awssdk.enhanced.dynamodb.internal.OptimisticLockingHelper.optimisticLocking;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Expression;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.VersionedRecord;
import software.amazon.awssdk.enhanced.dynamodb.model.DeleteItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.Record;
import software.amazon.awssdk.enhanced.dynamodb.model.TransactDeleteItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.TransactWriteItemsEnhancedRequest;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.DeleteTableRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

public class OptimisticLockingCrudTest extends LocalDynamoDbSyncTestBase {

    private static final TableSchema<Record> TABLE_SCHEMA = OptimisticLockingCrudSchemas.nonVersioned();
    private static final TableSchema<VersionedRecord> VERSIONED_RECORD_TABLE_SCHEMA =
        OptimisticLockingCrudSchemas.versioned(false);
    private static final TableSchema<VersionedRecord> VERSIONED_RECORD_WITH_DELETE_LOCKING_TABLE_SCHEMA =
        OptimisticLockingCrudSchemas.versioned(true);

    private final DynamoDbEnhancedClient enhancedClient = DynamoDbEnhancedClient.builder()
                                                                                .dynamoDbClient(getDynamoDbClient())
                                                                                .build();

    private final DynamoDbTable<Record> mappedTable =
        enhancedClient.table(getConcreteTableName("table-name"), TABLE_SCHEMA);
    private final DynamoDbTable<VersionedRecord> versionedRecordTable =
        enhancedClient.table(getConcreteTableName("versioned-table-name"), VERSIONED_RECORD_TABLE_SCHEMA);
    private final DynamoDbTable<VersionedRecord> versionedRecordWithDeleteLockingTable =
        enhancedClient.table(getConcreteTableName("versioned-delete-locking-table-name"),
                             VERSIONED_RECORD_WITH_DELETE_LOCKING_TABLE_SCHEMA);

    @Before
    public void createTable() {
        mappedTable.createTable(r -> r.provisionedThroughput(getDefaultProvisionedThroughput()));
        versionedRecordTable.createTable(r -> r.provisionedThroughput(getDefaultProvisionedThroughput()));
        versionedRecordWithDeleteLockingTable.createTable(r -> r.provisionedThroughput(getDefaultProvisionedThroughput()));
    }

    @After
    public void deleteTable() {
        getDynamoDbClient().deleteTable(
            DeleteTableRequest.builder()
                              .tableName(getConcreteTableName("table-name"))
                              .build());

        getDynamoDbClient().deleteTable(
            DeleteTableRequest.builder()
                              .tableName(getConcreteTableName("versioned-table-name"))
                              .build());

        getDynamoDbClient().deleteTable(
            DeleteTableRequest.builder()
                              .tableName(getConcreteTableName("versioned-delete-locking-table-name"))
                              .build());
    }

    // 1. deleteItem(T item) - on Non-versioned record
    // -> Optimistic Locking NOT applied -> unconditionally deletes the record
    @Test
    public void dleteItem_onNonVersionedRecord_skipsOptimisticLockingAndUnconditionallyDeletes() {
        Record item = new Record().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        mappedTable.putItem(item);
        Record savedItem = mappedTable.getItem(r -> r.key(recordKey));
        mappedTable.deleteItem(savedItem);

        Record deletedItem = mappedTable.getItem(r -> r.key(recordKey));
        assertThat(deletedItem).isNull();
    }

    // 2. deleteItem(T item) on Versioned record with useVersionOnDelete=false (default)
    // -> Optimistic Locking is not applied -> unconditionally deletes the record
    @Test
    public void deleteItem_onVersionedRecordWithoutDeleteLocking_skipsOptimisticLockingAndUnconditionallyDeletes() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordTable.putItem(item);
        VersionedRecord savedItem = versionedRecordTable.getItem(r -> r.key(recordKey));
        versionedRecordTable.deleteItem(savedItem);

        VersionedRecord deletedItem = versionedRecordTable.getItem(r -> r.key(recordKey));
        assertThat(deletedItem).isNull();
    }

    // 3. deleteItem(T item) on Versioned record with useVersionOnDelete=false (default), with stale version
    // -> Optimistic Locking is not applied -> unconditionally deletes the record
    @Test
    public void deleteItem_onVersionedRecordWithoutDeleteLockingAndStaleVersion_deletesItem() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordTable.putItem(item);
        VersionedRecord savedItem = versionedRecordTable.getItem(r -> r.key(recordKey));

        // Simulate a stale version by changing the version number
        savedItem.setVersion(2);
        versionedRecordTable.deleteItem(savedItem);

        VersionedRecord deletedItem = versionedRecordTable.getItem(r -> r.key(recordKey));

        // the item is deleted even though the version was stale because the old method does not apply optimistic locking
        assertThat(deletedItem).isNull();
    }

    // 4. deleteItem(T item) on Versioned record with useVersionOnDelete=false
    // -> Optimistic Locking NOT applied -> deletes the record
    @Test
    public void deleteItem_onVersionedRecord_noOptimisticLocking_deletesTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordTable.putItem(item);
        VersionedRecord savedItem = versionedRecordTable.getItem(r -> r.key(recordKey));

        // Update the item to change its version (new version = 2)
        savedItem.setStringAttribute("Updated Item");
        versionedRecordTable.updateItem(savedItem);

        // Delete with old version (version = 1) - should succeed (no optimistic locking because useVersionOnDelete=false)
        VersionedRecord oldVersionItem = new VersionedRecord().setId("123").setSort(10).setVersion(1);
        versionedRecordTable.deleteItem(oldVersionItem);

        VersionedRecord deletedItem = versionedRecordTable.getItem(r -> r.key(recordKey));
        assertThat(deletedItem).isNull();
    }

    // 5. deleteItem(T item) on Versioned record with useVersionOnDelete=true and versions match
    // -> Optimistic Locking is applied -> deletes the record
    @Test
    public void deleteItem_onVersionedRecord_optimisticLockingAndVersionsMatch_deletesTheRecord() {
        VersionedRecord item =
            new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordWithDeleteLockingTable.putItem(item);
        VersionedRecord savedItem =
            versionedRecordWithDeleteLockingTable.getItem(r -> r.key(recordKey));
        versionedRecordWithDeleteLockingTable.deleteItem(savedItem);

        VersionedRecord deletedItem =
            versionedRecordWithDeleteLockingTable.getItem(r -> r.key(recordKey));
        assertThat(deletedItem).isNull();
    }

    // 6. deleteItem(T item) on Versioned record with useVersionOnDelete=true and versions DO NOT match
    // -> Optimistic Locking applied -> does NOT delete the record
    @Test
    public void deleteItem_onVersionedRecord_optimisticLockingAndVersionsMismatch_doesNotDeleteTheRecord() {
        VersionedRecord item =
            new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordWithDeleteLockingTable.putItem(item);
        VersionedRecord savedItem =
            versionedRecordWithDeleteLockingTable.getItem(r -> r.key(recordKey));

        // Update the item to change its version (new version = 2)
        savedItem.setStringAttribute("Updated Item");
        versionedRecordWithDeleteLockingTable.updateItem(savedItem);

        // Try to delete with old version (version = 1) - should fail
        VersionedRecord oldVersionItem = new VersionedRecord().setId("123"
        ).setSort(10).setVersion(1);

        assertThatThrownBy(() -> versionedRecordWithDeleteLockingTable.deleteItem(oldVersionItem))
            .isInstanceOf(ConditionalCheckFailedException.class)
            .satisfies(e -> assertThat(e.getMessage()).contains("The conditional request failed"));
    }

    // 7. deleteItem(T item) on Versioned record with useVersionOnDelete=true and NULL version
    // -> Optimistic Locking applied -> does NOT delete the record
    @Test
    public void deleteItem_onVersionedRecord_optimisticLockingAndNullVersion_throwsException() {
        VersionedRecord item =
            new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordWithDeleteLockingTable.putItem(item);

        VersionedRecord savedItem =
            versionedRecordWithDeleteLockingTable.getItem(r -> r.key(recordKey));
        savedItem.setVersion(null);

        assertThatThrownBy(() -> versionedRecordWithDeleteLockingTable.deleteItem(savedItem))
            .isInstanceOf(IllegalStateException.class)
            .satisfies(e -> assertThat(e.getMessage()).contains(
                "Optimistic locking is enabled for delete, but version attribute is null: version"));
    }

    // 8. deleteItem(T item) on Versioned record with useVersionOnDelete=true, but item not found in DB
    // -> Optimistic Locking is applied -> ConditionalCheckFailedException (unlike unconditional delete)
    @Test
    public void deleteItem_onVersionedRecord_optimisticLockingButItemNotFoundInDb_doesNotDeleteTheRecord() {
        VersionedRecord item =
            new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        versionedRecordWithDeleteLockingTable.putItem(item);

        VersionedRecord nonExistingItem = new VersionedRecord().setId(
            "123").setSort(20).setStringAttribute("test").setVersion(1);

        assertThatThrownBy(() -> versionedRecordWithDeleteLockingTable.deleteItem(nonExistingItem))
            .isInstanceOf(ConditionalCheckFailedException.class)
            .satisfies(e -> assertThat(e.getMessage()).contains("The conditional request failed"));
    }

    // 8b. deleteItem(T item) with useVersionOnDelete=true after the item was already deleted
    // -> ConditionalCheckFailedException (master/unconditional delete would succeed with null)
    @Test
    public void deleteItem_onVersionedRecord_optimisticLockingAfterItemAlreadyDeleted_throwsConditionalCheckFailed() {
        VersionedRecord item =
            new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordWithDeleteLockingTable.putItem(item);
        VersionedRecord savedItem =
            versionedRecordWithDeleteLockingTable.getItem(r -> r.key(recordKey));

        versionedRecordWithDeleteLockingTable.deleteItem(savedItem);
        assertThat(versionedRecordWithDeleteLockingTable.getItem(r -> r.key(recordKey))).isNull();

        assertThatThrownBy(() -> versionedRecordWithDeleteLockingTable.deleteItem(savedItem))
            .isInstanceOf(ConditionalCheckFailedException.class)
            .satisfies(e -> assertThat(e.getMessage()).contains("The conditional request failed"));
    }

    // 9. deleteItem(DeleteItemEnhancedRequest) on VersionedRecord with Optimistic Locking true and versions match
    // -> Optimistic Locking is applied -> deletes the record
    @Test
    public void deleteItemWithRequest_onVersionedRecord_whenVersionsMatch_deletesTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordTable.putItem(item);
        VersionedRecord savedItem = versionedRecordTable.getItem(r -> r.key(recordKey));

        AttributeValue matchVersion = AttributeValue.builder().n(savedItem.getVersion().toString()).build();
        String versionAttributeName = "version";

        DeleteItemEnhancedRequest requestWithLocking =
            DeleteItemEnhancedRequest.builder()
                                     .key(recordKey)
                                     .optimisticLocking(matchVersion, versionAttributeName)
                                     .build();

        versionedRecordTable.deleteItem(requestWithLocking);

        VersionedRecord deletedItem = versionedRecordTable.getItem(r -> r.key(recordKey));
        assertThat(deletedItem).isNull();
    }

    // 10. deleteItem(DeleteItemEnhancedRequest) on VersionedRecord with Optimistic Locking true and versions DO NOT match
    // -> Optimistic Locking is applied -> does NOT delete the record
    @Test
    public void deleteItemWithRequest_onVersionedRecord_whenVersionsMismatch_doesNotDeleteTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordTable.putItem(item);

        AttributeValue mismatchVersion = AttributeValue.builder().n("2").build();
        String versionAttributeName = "version";

        DeleteItemEnhancedRequest requestWithLocking =
            DeleteItemEnhancedRequest.builder()
                                     .key(recordKey)
                                     .optimisticLocking(mismatchVersion, versionAttributeName)
                                     .build();

        assertThatThrownBy(() -> versionedRecordTable.deleteItem(requestWithLocking))
            .isInstanceOf(ConditionalCheckFailedException.class)
            .satisfies(e -> assertThat(e.getMessage()).contains("The conditional request failed"));
    }

    // 11. deleteItem(DeleteItemEnhancedRequest) with Optimistic Locking true, versions match + custom condition respected
    // -> Optimistic Locking is applied -> deletes the record
    @Test
    public void deleteItemWithRequest_whenOptimisticLockingAndCustomConditionAreRespected_deletesTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordTable.putItem(item);
        VersionedRecord savedItem = versionedRecordTable.getItem(r -> r.key(recordKey));

        Map<String, String> expressionNames = new HashMap<>();
        expressionNames.put("#stringAttribute", "stringAttribute");

        Map<String, AttributeValue> expressionValues = new HashMap<>();
        String matchingDatabaseValue = "test";
        expressionValues.put(":value", AttributeValue.fromS(matchingDatabaseValue));

        Expression conditionExpression =
            Expression.builder()
                      .expression("#stringAttribute = :value")
                      .expressionNames(Collections.unmodifiableMap(expressionNames))
                      .expressionValues(Collections.unmodifiableMap(expressionValues))
                      .build();

        AttributeValue matchVersion = AttributeValue.builder().n(savedItem.getVersion().toString()).build();
        String versionAttributeName = "version";

        DeleteItemEnhancedRequest requestWithLocking =
            DeleteItemEnhancedRequest.builder()
                                     .key(recordKey)
                                     .conditionExpression(conditionExpression)
                                     .optimisticLocking(matchVersion, versionAttributeName)
                                     .build();

        versionedRecordTable.deleteItem(requestWithLocking);

        VersionedRecord deletedItem = versionedRecordTable.getItem(r -> r.key(recordKey));
        assertThat(deletedItem).isNull();
    }

    // 12. deleteItem(DeleteItemEnhancedRequest) with Optimistic Locking true, versions match + custom condition not respected
    // -> Optimistic Locking is applied -> does not delete the record because of the failing custom condition
    @Test
    public void deleteItemWithRequest_whenOptimisticLockingConditionRespected_butCustomConditionFails_doesNotDeleteTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordTable.putItem(item);
        VersionedRecord savedItem = versionedRecordTable.getItem(r -> r.key(recordKey));

        Map<String, String> expressionNames = new HashMap<>();
        expressionNames.put("#stringAttribute", "stringAttribute");

        Map<String, AttributeValue> expressionValues = new HashMap<>();
        String nonMatchingDatabaseValue = "nonMatchingValue";
        expressionValues.put(":value", AttributeValue.fromS(nonMatchingDatabaseValue));

        Expression conditionExpression =
            Expression.builder()
                      .expression("#stringAttribute = :value")
                      .expressionNames(Collections.unmodifiableMap(expressionNames))
                      .expressionValues(Collections.unmodifiableMap(expressionValues))
                      .build();

        AttributeValue matchVersion = AttributeValue.builder().n(savedItem.getVersion().toString()).build();
        String versionAttributeName = "version";

        DeleteItemEnhancedRequest requestWithLocking =
            DeleteItemEnhancedRequest.builder()
                                     .key(recordKey)
                                     .conditionExpression(conditionExpression)
                                     .optimisticLocking(matchVersion, versionAttributeName)
                                     .build();

        assertThatThrownBy(() -> versionedRecordTable.deleteItem(requestWithLocking))
            .isInstanceOf(ConditionalCheckFailedException.class)
            .satisfies(e -> assertThat(e.getMessage()).contains("The conditional request failed"));
    }

    // 13. deleteItem(DeleteItemEnhancedRequest) with Optimistic Locking true, versions do not match + custom condition respected
    // -> does not delete the record
    @Test
    public void deleteItemWithRequest_whenCustomConditionRespected_butOptimisticConditionFails_doesNotDeleteTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        Map<String, String> expressionNames = new HashMap<>();
        expressionNames.put("#stringAttribute", "stringAttribute");

        Map<String, AttributeValue> expressionValues = new HashMap<>();
        String matchingDatabaseValue = "test";
        expressionValues.put(":value", AttributeValue.fromS(matchingDatabaseValue));

        Expression conditionExpression =
            Expression.builder()
                      .expression("#stringAttribute = :value")
                      .expressionNames(Collections.unmodifiableMap(expressionNames))
                      .expressionValues(Collections.unmodifiableMap(expressionValues))
                      .build();

        versionedRecordTable.putItem(item);

        AttributeValue mismatchVersion = AttributeValue.builder().n("2").build();
        String versionAttributeName = "version";

        DeleteItemEnhancedRequest requestWithLocking =
            DeleteItemEnhancedRequest.builder()
                                     .key(recordKey)
                                     .conditionExpression(conditionExpression)
                                     .optimisticLocking(mismatchVersion, versionAttributeName)
                                     .build();

        assertThatThrownBy(() -> versionedRecordTable.deleteItem(requestWithLocking))
            .isInstanceOf(ConditionalCheckFailedException.class)
            .satisfies(e -> assertThat(e.getMessage()).contains("The conditional request failed"));
    }

    // 14. deleteItem(DeleteItemEnhancedRequest) with Optimistic Locking true, versions do not match + custom condition fails
    // -> does not delete the record
    @Test
    public void deleteItemWithRequest_whenOptimisticLockingAndCustomConditionNotRespected_doesNotDeleteTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        Map<String, String> expressionNames = new HashMap<>();
        expressionNames.put("#stringAttribute", "stringAttribute");

        Map<String, AttributeValue> expressionValues = new HashMap<>();
        String nonMatchingDatabaseValue = "nonMatchingValue";
        expressionValues.put(":value", AttributeValue.fromS(nonMatchingDatabaseValue));

        Expression conditionExpression =
            Expression.builder()
                      .expression("#stringAttribute = :value")
                      .expressionNames(Collections.unmodifiableMap(expressionNames))
                      .expressionValues(Collections.unmodifiableMap(expressionValues))
                      .build();

        versionedRecordTable.putItem(item);

        AttributeValue mismatchVersion = AttributeValue.builder().n("2").build();
        String versionAttributeName = "version";

        DeleteItemEnhancedRequest requestWithLocking =
            DeleteItemEnhancedRequest.builder()
                                     .key(recordKey)
                                     .conditionExpression(conditionExpression)
                                     .optimisticLocking(mismatchVersion, versionAttributeName)
                                     .build();

        assertThatThrownBy(() -> versionedRecordTable.deleteItem(requestWithLocking))
            .isInstanceOf(ConditionalCheckFailedException.class)
            .satisfies(e -> assertThat(e.getMessage()).contains("The conditional request failed"));
    }

    // 15. deleteItem(Consumer<>) on VersionedRecord with Optimistic Locking true and versions match
    // -> Optimistic Locking is applied -> deletes the record
    @Test
    public void deleteItemWithConsumer_onVersionedRecord_whenVersionsMatch_deletesTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        AttributeValue matchVersion = AttributeValue.builder().n("1").build();
        String versionAttributeName = "version";

        versionedRecordTable.putItem(item);

        versionedRecordTable.deleteItem(r -> r
            .key(recordKey)
            .optimisticLocking(matchVersion, versionAttributeName));

        VersionedRecord deletedItem = versionedRecordTable.getItem(r -> r.key(recordKey));
        assertThat(deletedItem).isNull();
    }

    // 16. deleteItem(Consumer<>) on VersionedRecord with Optimistic Locking true and versions DO NOT match
    // -> Optimistic Locking is applied -> does NOT delete the record
    @Test
    public void deleteItemWithConsumer_onVersionedRecord_whenVersionsMismatch_doesNotDeleteTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordTable.putItem(item);

        AttributeValue mismatchVersion = AttributeValue.builder().n("2").build();
        String versionAttributeName = "version";

        assertThatThrownBy(() -> versionedRecordTable.deleteItem(r -> r
            .key(recordKey)
            .optimisticLocking(mismatchVersion, versionAttributeName))

        ).isInstanceOf(ConditionalCheckFailedException.class)
         .satisfies(e -> assertThat(e.getMessage()).contains("The conditional request failed"));
    }

    // 17. deleteItem(Consumer<>) with Optimistic Locking true, versions match + custom condition respected
    // -> Optimistic Locking is applied -> deletes the record
    @Test
    public void deleteItemWithConsumer_whenOptimisticLockingAndCustomConditionAreRespected_deletesTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordTable.putItem(item);
        VersionedRecord savedItem = versionedRecordTable.getItem(r -> r.key(recordKey));

        Map<String, String> expressionNames = new HashMap<>();
        expressionNames.put("#stringAttribute", "stringAttribute");

        Map<String, AttributeValue> expressionValues = new HashMap<>();
        String matchingDatabaseValue = "test";
        expressionValues.put(":value", AttributeValue.fromS(matchingDatabaseValue));

        Expression conditionExpression =
            Expression.builder()
                      .expression("#stringAttribute = :value")
                      .expressionNames(Collections.unmodifiableMap(expressionNames))
                      .expressionValues(Collections.unmodifiableMap(expressionValues))
                      .build();

        AttributeValue matchVersion = AttributeValue.builder().n(savedItem.getVersion().toString()).build();
        String versionAttributeName = "version";

        versionedRecordTable.deleteItem(r -> r
            .key(recordKey)
            .optimisticLocking(matchVersion, versionAttributeName)
            .conditionExpression(conditionExpression));

        VersionedRecord deletedItem = versionedRecordTable.getItem(r -> r.key(recordKey));
        assertThat(deletedItem).isNull();
    }

    // 18. deleteItem(Consumer<>) with Optimistic Locking true, versions match + custom condition not respected
    // -> Optimistic Locking is applied -> does not delete the record because of the failing custom condition
    @Test
    public void deleteItemWithConsumer_whenOptimisticLockingConditionRespected_butCustomConditionFails_doesNotDeleteTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordTable.putItem(item);
        VersionedRecord savedItem = versionedRecordTable.getItem(r -> r.key(recordKey));

        Map<String, String> expressionNames = new HashMap<>();
        expressionNames.put("#stringAttribute", "stringAttribute");

        Map<String, AttributeValue> expressionValues = new HashMap<>();
        String nonMatchingDatabaseValue = "nonMatchingValue";
        expressionValues.put(":value", AttributeValue.fromS(nonMatchingDatabaseValue));

        Expression conditionExpression =
            Expression.builder()
                      .expression("#stringAttribute = :value")
                      .expressionNames(Collections.unmodifiableMap(expressionNames))
                      .expressionValues(Collections.unmodifiableMap(expressionValues))
                      .build();

        AttributeValue matchVersion = AttributeValue.builder().n(savedItem.getVersion().toString()).build();
        String versionAttributeName = "version";

        assertThatThrownBy(() -> versionedRecordTable.deleteItem(r -> r
            .key(recordKey)
            .conditionExpression(conditionExpression)
            .optimisticLocking(matchVersion, versionAttributeName))

        ).isInstanceOf(ConditionalCheckFailedException.class)
         .satisfies(e -> assertThat(e.getMessage()).contains("The conditional request failed"));
    }

    // 19. deleteItem(Consumer<>) with Optimistic Locking true, versions do not match + custom condition respected
    // -> does not delete the record
    @Test
    public void deleteItemWithConsumer_whenCustomConditionRespected_butOptimisticConditionFails_doesNotDeleteTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        Map<String, String> expressionNames = new HashMap<>();
        expressionNames.put("#stringAttribute", "stringAttribute");

        Map<String, AttributeValue> expressionValues = new HashMap<>();
        String matchingDatabaseValue = "test";
        expressionValues.put(":value", AttributeValue.fromS(matchingDatabaseValue));

        Expression conditionExpression =
            Expression.builder()
                      .expression("#stringAttribute = :value")
                      .expressionNames(Collections.unmodifiableMap(expressionNames))
                      .expressionValues(Collections.unmodifiableMap(expressionValues))
                      .build();

        versionedRecordTable.putItem(item);

        AttributeValue mismatchVersion = AttributeValue.builder().n("2").build();
        String versionAttributeName = "version";

        assertThatThrownBy(() -> versionedRecordTable.deleteItem(r -> r
            .key(recordKey)
            .conditionExpression(conditionExpression)
            .optimisticLocking(mismatchVersion, versionAttributeName))

        ).isInstanceOf(ConditionalCheckFailedException.class)
         .satisfies(e -> assertThat(e.getMessage()).contains("The conditional request failed"));
    }

    // 20. deleteItem(Consumer<>) with Optimistic Locking true, versions do not match + custom condition fails
    // -> does not delete the record
    @Test
    public void deleteItemWithConsumer_whenOptimisticLockingAndCustomConditionNotRespected_doesNotDeleteTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        Map<String, String> expressionNames = new HashMap<>();
        expressionNames.put("#stringAttribute", "stringAttribute");

        Map<String, AttributeValue> expressionValues = new HashMap<>();
        String nonMatchingDatabaseValue = "nonMatchingValue";
        expressionValues.put(":value", AttributeValue.fromS(nonMatchingDatabaseValue));

        Expression conditionExpression =
            Expression.builder()
                      .expression("#stringAttribute = :value")
                      .expressionNames(Collections.unmodifiableMap(expressionNames))
                      .expressionValues(Collections.unmodifiableMap(expressionValues))
                      .build();

        versionedRecordTable.putItem(item);

        AttributeValue mismatchVersion = AttributeValue.builder().n("2").build();
        String versionAttributeName = "version";

        assertThatThrownBy(() -> versionedRecordTable.deleteItem(r -> r
            .key(recordKey)
            .conditionExpression(conditionExpression)
            .optimisticLocking(mismatchVersion, versionAttributeName))

        ).isInstanceOf(ConditionalCheckFailedException.class)
         .satisfies(e -> assertThat(e.getMessage()).contains("The conditional request failed"));
    }

    // 21. TransactWriteItems.deleteItem(T item) - on Non-versioned record
    // -> Optimistic Locking NOT applied -> deletes the record
    @Test
    public void transactDeleteItem_onNonVersionedRecord_deletesTheRecord() {
        Record item = new Record().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        mappedTable.putItem(item);

        enhancedClient.transactWriteItems(
            TransactWriteItemsEnhancedRequest.builder()
                                             .addDeleteItem(mappedTable, item)
                                             .build());

        Record deletedItem = mappedTable.getItem(r -> r.key(recordKey));
        assertThat(deletedItem).isNull();
    }

    // 22. TransactWriteItems.deleteItem(T item) - on Versioned record with useVersionOnDelete=false and versions match
    // -> Optimistic Locking is NOT applied -> deletes the record
    @Test
    public void transactDeleteItem_onVersionedRecord_whenVersionsMatch_skipsOptimisticLockingAndDeletesTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordTable.putItem(item);
        VersionedRecord savedItem = versionedRecordTable.getItem(r -> r.key(recordKey));

        enhancedClient.transactWriteItems(
            TransactWriteItemsEnhancedRequest.builder()
                                             .addDeleteItem(versionedRecordTable, savedItem)
                                             .build());

        VersionedRecord deletedItem = versionedRecordTable.getItem(r -> r.key(recordKey));
        assertThat(deletedItem).isNull();
    }

    // 23. TransactWriteItems.deleteItem(T item) - on Versioned record with useVersionOnDelete=false and versions do NOT match
    // -> Optimistic Locking is NOT applied -> deletes the record
    @Test
    public void transactDeleteItem_onVersionedRecord_whenVersionsMismatch_skipsOptimisticLockingAndDeletesTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordTable.putItem(item);
        VersionedRecord savedItem = versionedRecordTable.getItem(r -> r.key(recordKey));
        Integer mismatchedVersion = 2;
        savedItem.setVersion(mismatchedVersion);

        enhancedClient.transactWriteItems(
            TransactWriteItemsEnhancedRequest.builder()
                                             .addDeleteItem(versionedRecordTable, savedItem)
                                             .build());

        VersionedRecord deletedItem = versionedRecordTable.getItem(r -> r.key(recordKey));
        assertThat(deletedItem).isNull();
    }

    // 23b. TransactWriteItems.addDeleteItem(table, item) with useVersionOnDelete=true and matching version
    // -> Optimistic Locking is applied -> deletes the record
    @Test
    public void transactDeleteItem_onVersionedRecordWithDeleteLocking_whenVersionsMatch_deletesTheRecord() {
        VersionedRecord item =
            new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordWithDeleteLockingTable.putItem(item);
        VersionedRecord savedItem =
            versionedRecordWithDeleteLockingTable.getItem(r -> r.key(recordKey));

        enhancedClient.transactWriteItems(
            TransactWriteItemsEnhancedRequest.builder()
                                             .addDeleteItem(versionedRecordWithDeleteLockingTable, savedItem)
                                             .build());

        VersionedRecord deletedItem =
            versionedRecordWithDeleteLockingTable.getItem(r -> r.key(recordKey));
        assertThat(deletedItem).isNull();
    }

    // 23c. TransactWriteItems.addDeleteItem(table, item) with useVersionOnDelete=true and mismatched version
    // -> Optimistic Locking is applied -> does NOT delete the record
    @Test
    public void transactDeleteItem_onVersionedRecordWithDeleteLocking_whenVersionsMismatch_doesNotDeleteTheRecord() {
        VersionedRecord item =
            new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordWithDeleteLockingTable.putItem(item);
        VersionedRecord savedItem =
            versionedRecordWithDeleteLockingTable.getItem(r -> r.key(recordKey));
        savedItem.setVersion(2);

        TransactionCanceledException ex =
            assertThrows(TransactionCanceledException.class,
                         () -> enhancedClient.transactWriteItems(
                             TransactWriteItemsEnhancedRequest.builder()
                                                              .addDeleteItem(versionedRecordWithDeleteLockingTable, savedItem)
                                                              .build()));

        assertTrue(ex.hasCancellationReasons());
        assertEquals(1, ex.cancellationReasons().size());
        assertEquals("ConditionalCheckFailed", ex.cancellationReasons().get(0).code());

        VersionedRecord remainingItem =
            versionedRecordWithDeleteLockingTable.getItem(r -> r.key(recordKey));
        assertThat(remainingItem).isNotNull();
        assertThat(remainingItem.getVersion()).isEqualTo(1);
    }

    // 23d. TransactWriteItems.addDeleteItem(table, item) with useVersionOnDelete=true and null version
    // -> fails fast with IllegalStateException
    @Test
    public void transactDeleteItem_onVersionedRecordWithDeleteLocking_whenVersionNull_throwsException() {
        VersionedRecord item =
            new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordWithDeleteLockingTable.putItem(item);
        VersionedRecord savedItem =
            versionedRecordWithDeleteLockingTable.getItem(r -> r.key(recordKey));
        savedItem.setVersion(null);

        assertThatThrownBy(() -> TransactWriteItemsEnhancedRequest.builder()
                                                                  .addDeleteItem(versionedRecordWithDeleteLockingTable,
                                                                                 savedItem)
                                                                  .build())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Optimistic locking is enabled for delete, but version attribute is null: version");

        VersionedRecord remainingItem =
            versionedRecordWithDeleteLockingTable.getItem(r -> r.key(recordKey));
        assertThat(remainingItem).isNotNull();
    }

    // 24. TransactWriteItems with builder method on Versioned record and versions match
    // -> Optimistic Locking is applied -> deletes the record
    @Test
    public void transactDeleteItemWithRequest_onVersionedRecord_whenVersionsMatch_deletesTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordTable.putItem(item);
        VersionedRecord savedItem = versionedRecordTable.getItem(r -> r.key(recordKey));

        AttributeValue matchVersion = AttributeValue.builder().n(savedItem.getVersion().toString()).build();
        String versionAttributeName = "version";

        TransactDeleteItemEnhancedRequest requestWithLocking =
            TransactDeleteItemEnhancedRequest.builder()
                                             .key(recordKey)
                                             .optimisticLocking(matchVersion, versionAttributeName)
                                             .build();

        enhancedClient.transactWriteItems(
            TransactWriteItemsEnhancedRequest.builder()
                                             .addDeleteItem(versionedRecordTable, requestWithLocking)
                                             .build());

        VersionedRecord deletedItem = versionedRecordTable.getItem(r -> r.key(recordKey));
        assertThat(deletedItem).isNull();
    }

    // 25. TransactWriteItems with builder method on Versioned record and versions do NOT match
    // -> Optimistic Locking applied -> does NOT delete the record
    @Test
    public void transactDeleteItemWithRequest_onVersionedRecord_whenVersionsMismatch_doesNotDeleteTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordTable.putItem(item);

        AttributeValue mismatchVersion = AttributeValue.builder().n("2").build();
        String versionAttributeName = "version";

        TransactDeleteItemEnhancedRequest requestWithLocking =
            TransactDeleteItemEnhancedRequest.builder()
                                             .key(recordKey)
                                             .optimisticLocking(mismatchVersion, versionAttributeName)
                                             .build();

        TransactionCanceledException ex =
            assertThrows(TransactionCanceledException.class,
                         () -> enhancedClient.transactWriteItems(
                             TransactWriteItemsEnhancedRequest.builder()
                                                              .addDeleteItem(versionedRecordTable, requestWithLocking)
                                                              .build()));

        assertTrue(ex.hasCancellationReasons());
        assertEquals(1, ex.cancellationReasons().size());
        assertEquals("ConditionalCheckFailed", ex.cancellationReasons().get(0).code());
        assertEquals("The conditional request failed", ex.cancellationReasons().get(0).message());
    }

    // 26. deleteItem(DeleteItemEnhancedRequest) with Optimistic Locking true, versions match + custom condition respected
    // -> Optimistic Locking is applied -> deletes the record
    @Test
    public void transactDeleteItemWithRequest_whenOptimisticLockingAndCustomConditionAreRespected_deletesTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordTable.putItem(item);
        VersionedRecord savedItem = versionedRecordTable.getItem(r -> r.key(recordKey));

        Map<String, String> expressionNames = new HashMap<>();
        expressionNames.put("#stringAttribute", "stringAttribute");

        Map<String, AttributeValue> expressionValues = new HashMap<>();
        String matchingDatabaseValue = "test";
        expressionValues.put(":value", AttributeValue.fromS(matchingDatabaseValue));

        Expression conditionExpression =
            Expression.builder()
                      .expression("#stringAttribute = :value")
                      .expressionNames(Collections.unmodifiableMap(expressionNames))
                      .expressionValues(Collections.unmodifiableMap(expressionValues))
                      .build();

        AttributeValue matchVersion = AttributeValue.builder().n(savedItem.getVersion().toString()).build();
        String versionAttributeName = "version";

        TransactDeleteItemEnhancedRequest requestWithLocking =
            TransactDeleteItemEnhancedRequest.builder()
                                             .key(recordKey)
                                             .conditionExpression(conditionExpression)
                                             .optimisticLocking(matchVersion, versionAttributeName)
                                             .build();

        enhancedClient.transactWriteItems(
            TransactWriteItemsEnhancedRequest.builder()
                                             .addDeleteItem(versionedRecordTable, requestWithLocking)
                                             .build());

        VersionedRecord deletedItem = versionedRecordTable.getItem(r -> r.key(recordKey));
        assertThat(deletedItem).isNull();
    }

    // 27. deleteItem(DeleteItemEnhancedRequest) with Optimistic Locking true, versions match + custom condition not respected
    // -> Optimistic Locking is applied -> does not delete the record because of the failing custom condition
    @Test
    public void transactDeleteItemWithRequest_whenLockHoldsAndCustomConditionFails_doesNotDeleteTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordTable.putItem(item);
        VersionedRecord savedItem = versionedRecordTable.getItem(r -> r.key(recordKey));

        Map<String, String> expressionNames = new HashMap<>();
        expressionNames.put("#stringAttribute", "stringAttribute");

        Map<String, AttributeValue> expressionValues = new HashMap<>();
        String nonMatchingDatabaseValue = "nonMatchingValue";
        expressionValues.put(":value", AttributeValue.fromS(nonMatchingDatabaseValue));

        Expression conditionExpression =
            Expression.builder()
                      .expression("#stringAttribute = :value")
                      .expressionNames(Collections.unmodifiableMap(expressionNames))
                      .expressionValues(Collections.unmodifiableMap(expressionValues))
                      .build();

        AttributeValue matchVersion = AttributeValue.builder().n(savedItem.getVersion().toString()).build();
        String versionAttributeName = "version";

        TransactDeleteItemEnhancedRequest requestWithLocking =
            TransactDeleteItemEnhancedRequest.builder()
                                             .key(recordKey)
                                             .conditionExpression(conditionExpression)
                                             .optimisticLocking(matchVersion, versionAttributeName)
                                             .build();

        TransactionCanceledException ex =
            assertThrows(TransactionCanceledException.class,
                         () -> enhancedClient.transactWriteItems(
                             TransactWriteItemsEnhancedRequest.builder()
                                                              .addDeleteItem(versionedRecordTable, requestWithLocking)
                                                              .build()));

        assertTrue(ex.hasCancellationReasons());
        assertEquals(1, ex.cancellationReasons().size());
        assertEquals("ConditionalCheckFailed", ex.cancellationReasons().get(0).code());
        assertEquals("The conditional request failed", ex.cancellationReasons().get(0).message());
    }

    // 28. deleteItem(DeleteItemEnhancedRequest) with Optimistic Locking true, versions do not match + custom condition respected
    // -> does not delete the record
    @Test
    public void transactDeleteItemWithRequest_whenCustomConditionRespected_butOptimisticConditionFails_doesNotDeleteTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        Map<String, String> expressionNames = new HashMap<>();
        expressionNames.put("#stringAttribute", "stringAttribute");

        Map<String, AttributeValue> expressionValues = new HashMap<>();
        String matchingDatabaseValue = "test";
        expressionValues.put(":value", AttributeValue.fromS(matchingDatabaseValue));

        Expression conditionExpression =
            Expression.builder()
                      .expression("#stringAttribute = :value")
                      .expressionNames(Collections.unmodifiableMap(expressionNames))
                      .expressionValues(Collections.unmodifiableMap(expressionValues))
                      .build();

        versionedRecordTable.putItem(item);

        AttributeValue mismatchVersion = AttributeValue.builder().n("2").build();
        String versionAttributeName = "version";

        TransactDeleteItemEnhancedRequest requestWithLocking =
            TransactDeleteItemEnhancedRequest.builder()
                                             .key(recordKey)
                                             .conditionExpression(conditionExpression)
                                             .optimisticLocking(mismatchVersion, versionAttributeName)
                                             .build();

        TransactionCanceledException ex =
            assertThrows(TransactionCanceledException.class,
                         () -> enhancedClient.transactWriteItems(
                             TransactWriteItemsEnhancedRequest.builder()
                                                              .addDeleteItem(versionedRecordTable, requestWithLocking)
                                                              .build()));

        assertTrue(ex.hasCancellationReasons());
        assertEquals(1, ex.cancellationReasons().size());
        assertEquals("ConditionalCheckFailed", ex.cancellationReasons().get(0).code());
        assertEquals("The conditional request failed", ex.cancellationReasons().get(0).message());
    }

    // 29. deleteItem(DeleteItemEnhancedRequest) with Optimistic Locking true, versions do not match + custom condition fails
    // -> does not delete the record
    @Test
    public void transactDeleteItemWithRequest_whenOptimisticLockingAndCustomConditionNotRespected_doesNotDeleteTheRecord() {
        VersionedRecord item = new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        Map<String, String> expressionNames = new HashMap<>();
        expressionNames.put("#stringAttribute", "stringAttribute");

        Map<String, AttributeValue> expressionValues = new HashMap<>();
        String nonMatchingDatabaseValue = "nonMatchingValue";
        expressionValues.put(":value", AttributeValue.fromS(nonMatchingDatabaseValue));

        Expression conditionExpression =
            Expression.builder()
                      .expression("#stringAttribute = :value")
                      .expressionNames(Collections.unmodifiableMap(expressionNames))
                      .expressionValues(Collections.unmodifiableMap(expressionValues))
                      .build();

        versionedRecordTable.putItem(item);

        AttributeValue mismatchVersion = AttributeValue.builder().n("2").build();
        String versionAttributeName = "version";

        TransactDeleteItemEnhancedRequest requestWithLocking =
            TransactDeleteItemEnhancedRequest.builder()
                                             .key(recordKey)
                                             .conditionExpression(conditionExpression)
                                             .optimisticLocking(mismatchVersion, versionAttributeName)
                                             .build();

        TransactionCanceledException ex =
            assertThrows(TransactionCanceledException.class,
                         () -> enhancedClient.transactWriteItems(
                             TransactWriteItemsEnhancedRequest.builder()
                                                              .addDeleteItem(versionedRecordTable, requestWithLocking)
                                                              .build()));

        assertTrue(ex.hasCancellationReasons());
        assertEquals(1, ex.cancellationReasons().size());
        assertEquals("ConditionalCheckFailed", ex.cancellationReasons().get(0).code());
        assertEquals("The conditional request failed", ex.cancellationReasons().get(0).message());
    }

    // 30. deleteItem(DeleteItemEnhancedRequest) with Optimistic Locking true + custom condition respected
    // -> deletes the record
    @Test
    public void deleteItemWithRequest_whenOptimisticLockingHelperMergesConditionAndCustomConditionRespected_deletesTheRecord() {
        VersionedRecord item =
            new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordWithDeleteLockingTable.putItem(item);
        VersionedRecord savedItem =
            versionedRecordWithDeleteLockingTable.getItem(r -> r.key(recordKey));

        Map<String, String> expressionNames = new HashMap<>();
        expressionNames.put("#stringAttribute", "stringAttribute");

        Map<String, AttributeValue> expressionValues = new HashMap<>();
        expressionValues.put(":value", AttributeValue.fromS("test"));

        Expression conditionExpression =
            Expression.builder()
                      .expression("#stringAttribute = :value")
                      .expressionNames(Collections.unmodifiableMap(expressionNames))
                      .expressionValues(Collections.unmodifiableMap(expressionValues))
                      .build();

        DeleteItemEnhancedRequest.Builder requestBuilder =
            DeleteItemEnhancedRequest.builder()
                                     .key(recordKey)
                                     .conditionExpression(conditionExpression);

        DeleteItemEnhancedRequest requestWithMergedConditions =
            optimisticLocking(requestBuilder,
                              AttributeValue.builder().n(savedItem.getVersion().toString()).build(),
                              "version");

        versionedRecordWithDeleteLockingTable.deleteItem(requestWithMergedConditions);

        VersionedRecord deletedItem =
            versionedRecordWithDeleteLockingTable.getItem(r -> r.key(recordKey));
        assertThat(deletedItem).isNull();
    }

    // 31. deleteItem(DeleteItemEnhancedRequest) with Optimistic Locking true + custom condition fails
    // -> does NOT delete the record
    @Test
    public void deleteItemWithRequest_whenOptimisticLockingHelperMergesConditionAndCustomConditionFails_doesNotDeleteTheRecord() {
        VersionedRecord item =
            new VersionedRecord().setId("123").setSort(10).setStringAttribute("test");
        Key recordKey = Key.builder().partitionValue(item.getId()).sortValue(item.getSort()).build();

        versionedRecordWithDeleteLockingTable.putItem(item);
        VersionedRecord savedItem =
            versionedRecordWithDeleteLockingTable.getItem(r -> r.key(recordKey));

        Map<String, String> expressionNames = new HashMap<>();
        expressionNames.put("#stringAttribute", "stringAttribute");

        Map<String, AttributeValue> expressionValues = new HashMap<>();
        expressionValues.put(":value", AttributeValue.fromS("nonMatchingValue"));

        Expression conditionExpression =
            Expression.builder()
                      .expression("#stringAttribute = :value")
                      .expressionNames(Collections.unmodifiableMap(expressionNames))
                      .expressionValues(Collections.unmodifiableMap(expressionValues))
                      .build();

        DeleteItemEnhancedRequest.Builder requestBuilder =
            DeleteItemEnhancedRequest.builder()
                                     .key(recordKey)
                                     .conditionExpression(conditionExpression);

        DeleteItemEnhancedRequest requestWithMergedConditions =
            optimisticLocking(requestBuilder,
                              AttributeValue.builder().n(savedItem.getVersion().toString()).build(),
                              "version");

        assertThatThrownBy(() -> versionedRecordWithDeleteLockingTable.deleteItem(requestWithMergedConditions))
            .isInstanceOf(ConditionalCheckFailedException.class)
            .satisfies(e -> assertThat(e.getMessage()).contains("The conditional request failed"));
    }
}