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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbAsyncTable;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedAsyncClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClientExtension;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.MappedTableResource;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.BatchWriteItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.BatchWriteResult;
import software.amazon.awssdk.enhanced.dynamodb.model.DeleteItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.DeleteItemEnhancedResponse;
import software.amazon.awssdk.enhanced.dynamodb.model.TransactWriteItemsEnhancedRequest;
import software.amazon.awssdk.services.dynamodb.DynamoDbAsyncClient;
import software.amazon.awssdk.services.dynamodb.model.DeleteTableRequest;

public class OptimisticLockingDeleteCoverageAsyncTest
    extends AbstractOptimisticLockingDeleteCoverageTest<DynamoDbEnhancedAsyncClient> {
    private final DynamoDbAsyncClient dynamoDbClient = localDynamoDb().createAsyncClient();
    private final DynamoDbEnhancedAsyncClient enhancedClient =
        DynamoDbEnhancedAsyncClient.builder().dynamoDbClient(dynamoDbClient).build();

    @Override
    DynamoDbEnhancedAsyncClient defaultClient() {
        return enhancedClient;
    }

    @Override
    DynamoDbEnhancedAsyncClient extensionClient(DynamoDbEnhancedClientExtension... extensions) {
        return DynamoDbEnhancedAsyncClient.builder().dynamoDbClient(dynamoDbClient).extensions(extensions).build();
    }

    @Override
    <T> TestTable<T> createClientTable(DynamoDbEnhancedAsyncClient client, String tableName, TableSchema<T> schema) {
        DynamoDbAsyncTable<T> table = client.table(tableName, schema);
        table.createTable(r -> r.provisionedThroughput(getDefaultProvisionedThroughput())).join();
        return new TestTable<T>() {
            @Override
            public MappedTableResource<T> mappedTable() {
                return table;
            }

            @Override
            public void putItem(T item) {
                table.putItem(item).join();
            }

            @Override
            public T getItem(Key key) {
                return table.getItem(key).join();
            }

            @Override
            public T updateItem(T item) {
                return assertDoesNotThrow(() -> table.updateItem(item)).join();
            }

            @Override
            public void deleteItem(T item) {
                assertDoesNotThrow(() -> table.deleteItem(item)).join();
            }

            @Override
            public void deleteItem(Key key) {
                assertDoesNotThrow(() -> table.deleteItem(key)).join();
            }

            @Override
            public void deleteItem(Consumer<DeleteItemEnhancedRequest.Builder> request) {
                assertDoesNotThrow(() -> table.deleteItem(request)).join();
            }

            @Override
            public DeleteItemEnhancedResponse<T> deleteItemWithResponse(
                Consumer<DeleteItemEnhancedRequest.Builder> request) {
                return assertDoesNotThrow(() -> table.deleteItemWithResponse(request)).join();
            }
        };
    }

    @Override
    void deleteTable(String tableName) {
        dynamoDbClient.deleteTable(DeleteTableRequest.builder().tableName(tableName).build()).join();
    }

    @Override
    void transactWriteItems(DynamoDbEnhancedAsyncClient client,
                            Consumer<TransactWriteItemsEnhancedRequest.Builder> request) {
        assertDoesNotThrow(() -> client.transactWriteItems(request)).join();
    }

    @Override
    BatchWriteResult batchWriteItem(Consumer<BatchWriteItemEnhancedRequest.Builder> request) {
        return enhancedClient.batchWriteItem(request).join();
    }

    @Override
    <E extends Throwable> E assertFailure(Class<E> type, Runnable action) {
        CompletionException failure = assertThrows(CompletionException.class, action::run);
        return assertInstanceOf(type, failure.getCause());
    }
}
