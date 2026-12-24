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

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.function.Consumer;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClientExtension;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.MappedTableResource;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.BatchWriteItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.BatchWriteResult;
import software.amazon.awssdk.enhanced.dynamodb.model.DeleteItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.DeleteItemEnhancedResponse;
import software.amazon.awssdk.enhanced.dynamodb.model.TransactWriteItemsEnhancedRequest;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.DeleteTableRequest;

public class OptimisticLockingDeleteCoverageTest
    extends AbstractOptimisticLockingDeleteCoverageTest<DynamoDbEnhancedClient> {
    private final DynamoDbClient dynamoDbClient = localDynamoDb().createClient();
    private final DynamoDbEnhancedClient enhancedClient =
        DynamoDbEnhancedClient.builder().dynamoDbClient(dynamoDbClient).build();

    @Override
    DynamoDbEnhancedClient defaultClient() {
        return enhancedClient;
    }

    @Override
    DynamoDbEnhancedClient extensionClient(DynamoDbEnhancedClientExtension... extensions) {
        return DynamoDbEnhancedClient.builder().dynamoDbClient(dynamoDbClient).extensions(extensions).build();
    }

    @Override
    <T> TestTable<T> createClientTable(DynamoDbEnhancedClient client, String tableName, TableSchema<T> schema) {
        DynamoDbTable<T> table = client.table(tableName, schema);
        table.createTable(r -> r.provisionedThroughput(getDefaultProvisionedThroughput()));
        return new TestTable<T>() {
            @Override
            public MappedTableResource<T> mappedTable() {
                return table;
            }

            @Override
            public void putItem(T item) {
                table.putItem(item);
            }

            @Override
            public T getItem(Key key) {
                return table.getItem(key);
            }

            @Override
            public T updateItem(T item) {
                return table.updateItem(item);
            }

            @Override
            public void deleteItem(T item) {
                table.deleteItem(item);
            }

            @Override
            public void deleteItem(Key key) {
                table.deleteItem(key);
            }

            @Override
            public void deleteItem(Consumer<DeleteItemEnhancedRequest.Builder> request) {
                table.deleteItem(request);
            }

            @Override
            public DeleteItemEnhancedResponse<T> deleteItemWithResponse(
                Consumer<DeleteItemEnhancedRequest.Builder> request) {
                return table.deleteItemWithResponse(request);
            }
        };
    }

    @Override
    void deleteTable(String tableName) {
        dynamoDbClient.deleteTable(DeleteTableRequest.builder().tableName(tableName).build());
    }

    @Override
    void transactWriteItems(DynamoDbEnhancedClient client,
                            Consumer<TransactWriteItemsEnhancedRequest.Builder> request) {
        client.transactWriteItems(request);
    }

    @Override
    BatchWriteResult batchWriteItem(Consumer<BatchWriteItemEnhancedRequest.Builder> request) {
        return enhancedClient.batchWriteItem(request);
    }

    @Override
    <E extends Throwable> E assertFailure(Class<E> type, Runnable action) {
        return assertThrows(type, action::run);
    }
}
