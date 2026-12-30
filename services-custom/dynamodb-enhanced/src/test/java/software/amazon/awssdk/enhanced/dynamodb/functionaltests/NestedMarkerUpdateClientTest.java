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
import static org.assertj.core.api.Assertions.catchThrowable;
import static software.amazon.awssdk.enhanced.dynamodb.AttributeConverterProvider.defaultProvider;

import java.util.concurrent.CompletionException;
import java.util.function.Supplier;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import software.amazon.awssdk.enhanced.dynamodb.AttributeValueType;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbAsyncTable;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedAsyncClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableMetadata;
import software.amazon.awssdk.enhanced.dynamodb.document.DocumentTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.document.EnhancedDocument;
import software.amazon.awssdk.enhanced.dynamodb.model.IgnoreNullsMode;
import software.amazon.awssdk.enhanced.dynamodb.model.TransactUpdateItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.UpdateItemEnhancedRequest;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.DeleteTableRequest;

/**
 * Checks that the sync, async and transactional update paths all reject caller names that contain the nested update
 * marker, and that they leave the stored item unchanged.
 */
public class NestedMarkerUpdateClientTest extends LocalDynamoDbAsyncTestBase {
    private static final String ORIGINAL = "{\"id\":\"user-1\",\"profile\":{\"role\":\"user\"}}";
    private static final String FORGED = "{\"id\":\"user-1\",\"profile_NESTED_ATTR_UPDATE_role\":\"admin\"}";
    private static final String NESTED = "{\"id\":\"user-1\",\"profile\":{\"role\":\"editor\"}}";

    private final DynamoDbClient dynamoDbClient = localDynamoDb().createClient();
    private final DocumentTableSchema schema =
        DocumentTableSchema.builder()
                           .addIndexPartitionKey(TableMetadata.primaryIndexName(), "id", AttributeValueType.S)
                           .attributeConverterProviders(defaultProvider())
                           .build();

    private DynamoDbEnhancedClient enhancedClient;
    private DynamoDbEnhancedAsyncClient enhancedAsyncClient;
    private DynamoDbTable<EnhancedDocument> table;
    private DynamoDbAsyncTable<EnhancedDocument> asyncTable;

    @Before
    public void createTable() {
        enhancedClient = DynamoDbEnhancedClient.builder().dynamoDbClient(dynamoDbClient).build();
        enhancedAsyncClient = DynamoDbEnhancedAsyncClient.builder().dynamoDbClient(getDynamoDbAsyncClient()).build();
        table = enhancedClient.table(getConcreteTableName("nested-marker"), schema);
        asyncTable = enhancedAsyncClient.table(getConcreteTableName("nested-marker"), schema);
        table.createTable(r -> r.provisionedThroughput(getDefaultProvisionedThroughput()));
        table.putItem(document(ORIGINAL));
    }

    @After
    public void deleteTable() {
        dynamoDbClient.deleteTable(DeleteTableRequest.builder().tableName(getConcreteTableName("nested-marker")).build());
    }

    @Test
    public void syncUpdateItem_markerName_rejectedAndItemUnchanged() {
        assertRejected(() -> table.updateItem(scalarOnly(FORGED)));
    }

    @Test
    public void asyncUpdateItem_markerName_rejectedAndItemUnchanged() {
        assertRejected(() -> asyncTable.updateItem(scalarOnly(FORGED)).join());
    }

    @Test
    public void syncTransactUpdate_markerName_rejectedAndItemUnchanged() {
        assertRejected(() -> {
            enhancedClient.transactWriteItems(r -> r.addUpdateItem(table, transactScalarOnly(FORGED)));
            return null;
        });
    }

    @Test
    public void asyncTransactUpdate_markerName_rejectedAndItemUnchanged() {
        assertRejected(() -> enhancedAsyncClient.transactWriteItems(r -> r.addUpdateItem(asyncTable,
                                                                                         transactScalarOnly(FORGED)))
                                                .join());
    }

    @Test
    public void asyncUpdateItem_scalarOnlyNestedUpdate_writesNestedPath() {
        asyncTable.updateItem(scalarOnly(NESTED)).join();

        assertStoredRole("editor");
    }

    @Test
    public void asyncTransactUpdate_scalarOnlyNestedUpdate_writesNestedPath() {
        enhancedAsyncClient.transactWriteItems(r -> r.addUpdateItem(asyncTable, transactScalarOnly(NESTED))).join();

        assertStoredRole("editor");
    }

    @Test
    public void syncTransactUpdate_scalarOnlyNestedUpdate_writesNestedPath() {
        enhancedClient.transactWriteItems(r -> r.addUpdateItem(table, transactScalarOnly(NESTED)));

        assertStoredRole("editor");
    }

    private void assertRejected(Supplier<?> call) {
        Throwable thrown = catchThrowable(call::get);
        if (thrown instanceof CompletionException) {
            thrown = thrown.getCause();
        }

        assertThat(thrown).isInstanceOf(IllegalArgumentException.class)
                          .hasMessageContaining("profile_NESTED_ATTR_UPDATE_role")
                          .hasMessageContaining("reserved marker");
        assertStoredRole("user");
        assertThat(storedItem().toMap()).containsOnlyKeys("id", "profile");
    }

    private void assertStoredRole(String role) {
        assertThat(storedItem().getMapOfUnknownType("profile").get("role").s()).isEqualTo(role);
    }

    private EnhancedDocument storedItem() {
        return table.getItem(Key.builder().partitionValue("user-1").build());
    }

    private static EnhancedDocument document(String json) {
        return EnhancedDocument.builder().attributeConverterProviders(defaultProvider()).json(json).build();
    }

    private static UpdateItemEnhancedRequest<EnhancedDocument> scalarOnly(String json) {
        return UpdateItemEnhancedRequest.builder(EnhancedDocument.class)
                                        .item(document(json))
                                        .ignoreNullsMode(IgnoreNullsMode.SCALAR_ONLY)
                                        .build();
    }

    private static TransactUpdateItemEnhancedRequest<EnhancedDocument> transactScalarOnly(String json) {
        return TransactUpdateItemEnhancedRequest.builder(EnhancedDocument.class)
                                                .item(document(json))
                                                .ignoreNullsMode(IgnoreNullsMode.SCALAR_ONLY)
                                                .build();
    }
}
