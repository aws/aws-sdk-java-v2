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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbAsyncTable;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedAsyncClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.services.dynamodb.DynamoDbAsyncClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.DeleteTableRequest;

/**
 * Tests that collection attributes survive a DynamoDB Local put and get.
 * <p>
 * The test runs for the synchronous client and the asynchronous client. One put and one get is the integration
 * coverage kept for this provider.
 * <p>
 * Scan, query, batch, and transaction use the same mapper as put and get. Schema construction and converter
 * lookup belong in the unit tests.
 */
public class DefaultAttributeConverterProviderOperationsTest extends LocalDynamoDbTestBase {

    private static final String ITEM_ID = "id-1";
    private static final long OPERATION_TIMEOUT_SECONDS = 10;

    @BeforeAll
    public static void startLocalDynamoDb() {
        localDynamoDb().start();
    }

    @AfterAll
    public static void stopLocalDynamoDbForJunit5() {
        localDynamoDb().stop();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(DynamoDbEnhancedClientType.class)
    @DisplayName("Get returns stored collection attributes in insertion order")
    public void putItemThenGetItem_whenTableContainsCompleteItem_reconstructsLinkedCollections(
        DynamoDbEnhancedClientType clientType) throws ExecutionException {
        try (ConverterRecordOperations operations = operationsFor(clientType)) {
            operations.createTable();
            try {
                operations.putItem(populatedConverterRecord());

                ConverterRecord result = operations.getItem(itemKey());

                assertReconstructedCollections(result);
            } finally {
                operations.deleteTable();
            }
        }
    }

    private ConverterRecordOperations operationsFor(DynamoDbEnhancedClientType clientType) {
        return clientType == DynamoDbEnhancedClientType.SYNC ? new SyncOperations() : new AsyncOperations();
    }

    private static Key itemKey() {
        return Key.builder().partitionValue(ITEM_ID).build();
    }

    private static ConverterRecord populatedConverterRecord() {
        ConverterRecord record = new ConverterRecord();
        record.setId(ITEM_ID);
        record.setCounters(oneCounter());
        record.setLabels(oneLabel());
        record.setEvents(oneEvent());
        return record;
    }

    private static LinkedHashMap<String, Integer> oneCounter() {
        LinkedHashMap<String, Integer> counters = new LinkedHashMap<>();
        counters.put("count", 1);
        return counters;
    }

    private static LinkedHashSet<String> oneLabel() {
        LinkedHashSet<String> labels = new LinkedHashSet<>();
        labels.add("red");
        return labels;
    }

    private static ArrayList<String> oneEvent() {
        ArrayList<String> events = new ArrayList<>();
        events.add("created");
        return events;
    }

    private static void assertReconstructedCollections(ConverterRecord record) {
        assertThat(record.getId()).isEqualTo(ITEM_ID);
        assertThat(record.getCounters()).isInstanceOf(LinkedHashMap.class).isEqualTo(oneCounter());
        assertThat(record.getLabels()).isInstanceOf(LinkedHashSet.class).isEqualTo(oneLabel());
        assertThat(record.getEvents()).isInstanceOf(ArrayList.class).isEqualTo(oneEvent());
    }

    private static <T> T await(CompletableFuture<T> future) throws ExecutionException {
        try {
            return future.get(OPERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new IllegalStateException(
                "DynamoDB Local operation timed out after " + OPERATION_TIMEOUT_SECONDS + " seconds.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for a DynamoDB Local operation.", e);
        }
    }

    /**
     * Runs put and get for one DynamoDB Local table and closes the client that owns the connection.
     */
    private interface ConverterRecordOperations extends AutoCloseable {
        void createTable() throws ExecutionException;

        void deleteTable() throws ExecutionException;

        void putItem(ConverterRecord record) throws ExecutionException;

        ConverterRecord getItem(Key key) throws ExecutionException;

        @Override
        void close();
    }

    private final class SyncOperations implements ConverterRecordOperations {
        private final DynamoDbClient dynamoDbClient = localDynamoDb().createClient();
        private final DynamoDbEnhancedClient enhancedClient =
            DynamoDbEnhancedClient.builder().dynamoDbClient(dynamoDbClient).build();
        private final String tableName = getConcreteTableName("table-name");
        private final DynamoDbTable<ConverterRecord> table =
            enhancedClient.table(tableName, TableSchema.fromBean(ConverterRecord.class));

        @Override
        public void createTable() {
            table.createTable(r -> r.provisionedThroughput(getDefaultProvisionedThroughput()));
        }

        @Override
        public void deleteTable() {
            dynamoDbClient.deleteTable(DeleteTableRequest.builder().tableName(tableName).build());
        }

        @Override
        public void putItem(ConverterRecord record) {
            table.putItem(record);
        }

        @Override
        public ConverterRecord getItem(Key key) {
            return table.getItem(key);
        }

        @Override
        public void close() {
            dynamoDbClient.close();
        }
    }

    private final class AsyncOperations implements ConverterRecordOperations {
        private final DynamoDbAsyncClient dynamoDbAsyncClient = localDynamoDb().createAsyncClient();
        private final DynamoDbEnhancedAsyncClient enhancedClient =
            DynamoDbEnhancedAsyncClient.builder().dynamoDbClient(dynamoDbAsyncClient).build();
        private final String tableName = getConcreteTableName("table-name");
        private final DynamoDbAsyncTable<ConverterRecord> table =
            enhancedClient.table(tableName, TableSchema.fromBean(ConverterRecord.class));

        @Override
        public void createTable() throws ExecutionException {
            await(table.createTable(r -> r.provisionedThroughput(getDefaultProvisionedThroughput())));
        }

        @Override
        public void deleteTable() throws ExecutionException {
            await(dynamoDbAsyncClient.deleteTable(DeleteTableRequest.builder().tableName(tableName).build()));
        }

        @Override
        public void putItem(ConverterRecord record) throws ExecutionException {
            await(table.putItem(record));
        }

        @Override
        public ConverterRecord getItem(Key key) throws ExecutionException {
            return await(table.getItem(key));
        }

        @Override
        public void close() {
            dynamoDbAsyncClient.close();
        }
    }

    /**
     * Holds the map, set, and list written by the DynamoDB Local round trip.
     */
    @DynamoDbBean
    public static class ConverterRecord {
        private String id;
        private Map<String, Integer> counters;
        private Set<String> labels;
        private List<String> events;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public Map<String, Integer> getCounters() {
            return counters;
        }

        public void setCounters(Map<String, Integer> counters) {
            this.counters = counters;
        }

        public Set<String> getLabels() {
            return labels;
        }

        public void setLabels(Set<String> labels) {
            this.labels = labels;
        }

        public List<String> getEvents() {
            return events;
        }

        public void setEvents(List<String> events) {
            this.events = events;
        }
    }
}
