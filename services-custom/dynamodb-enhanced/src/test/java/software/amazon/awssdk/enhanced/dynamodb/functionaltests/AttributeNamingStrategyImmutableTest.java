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
import static software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.NamingStrategyModels.NamingImmutableCustomer.EMAIL_INDEX;
import static software.amazon.awssdk.enhanced.dynamodb.internal.AttributeValues.stringValue;

import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.NamingStrategyModels.NamingImmutableCustomer;
import software.amazon.awssdk.enhanced.dynamodb.mapper.BuiltInAttributeNamingStrategy;
import software.amazon.awssdk.enhanced.dynamodb.mapper.ImmutableTableSchemaParams;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.ResourceNotFoundException;

/**
 * Checks that an immutable item stores literal names for a write, a read, an update, and one index.
 */
public class AttributeNamingStrategyImmutableTest extends LocalDynamoDbSyncTestBase {

    private DynamoDbTable<NamingImmutableCustomer> mappedTable;
    private String tableName;

    /**
     * Creates the immutable table and writes one customer.
     */
    @Before
    public void createTable() {
        DynamoDbEnhancedClient enhancedClient = DynamoDbEnhancedClient.builder().dynamoDbClient(getDynamoDbClient()).build();
        tableName = getConcreteTableName("naming-immutable");
        mappedTable = enhancedClient.table(tableName, TableSchema.fromImmutableClass(
            ImmutableTableSchemaParams.builder(NamingImmutableCustomer.class)
                                      .attributeNamingStrategy(BuiltInAttributeNamingStrategy.LOWER_SNAKE_CASE)
                                      .build()));
        mappedTable.createTable();
        mappedTable.putItem(NamingImmutableCustomer.builder()
                                                   .id("id-1")
                                                   .customerId("c-1")
                                                   .emailAddress("c-1@example.com")
                                                   .build());
    }

    /**
     * Deletes the immutable table.
     */
    @After
    public void deleteTable() {
        try {
            getDynamoDbClient().deleteTable(request -> request.tableName(tableName));
        } catch (ResourceNotFoundException ignored) {
            // The table was not created.
        }
    }

    @Test
    public void putGetUpdateAndQuery_whenLowerSnakeCase_usesLiteralNames() {
        assertThat(NamingStrategySupport.lowLevelByKey(getDynamoDbClient(), tableName, "id", "id-1"))
            .containsEntry("customer_id", stringValue("c-1"))
            .containsEntry("email_address", stringValue("c-1@example.com"));
        assertThat(mappedTable.getItem(Key.builder().partitionValue("id-1").build()).customerId()).isEqualTo("c-1");

        mappedTable.updateItem(NamingImmutableCustomer.builder()
                                                      .id("id-1")
                                                      .customerId("c-2")
                                                      .emailAddress("c-1@example.com")
                                                      .build());

        assertThat(NamingStrategySupport.lowLevelByKey(getDynamoDbClient(), tableName, "id", "id-1"))
            .containsEntry("customer_id", stringValue("c-2"));
        assertThat(mappedTable.describeTable().table().globalSecondaryIndexes())
            .extracting(index -> index.indexName()).contains(EMAIL_INDEX);
        assertThat(mappedTable.describeTable().table().globalSecondaryIndexes().get(0).keySchema())
            .extracting(KeySchemaElement::attributeName).containsExactly("email_address");

        List<NamingImmutableCustomer> found = new ArrayList<>();
        mappedTable.index(EMAIL_INDEX)
                   .query(QueryConditional.keyEqualTo(Key.builder().partitionValue("c-1@example.com").build()))
                   .forEach(page -> found.addAll(page.items()));
        assertThat(found).extracting(NamingImmutableCustomer::customerId).containsExactly("c-2");
    }
}
