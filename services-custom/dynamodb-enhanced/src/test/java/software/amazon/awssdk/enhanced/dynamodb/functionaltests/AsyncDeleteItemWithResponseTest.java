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
import static software.amazon.awssdk.enhanced.dynamodb.mapper.StaticAttributeTags.primaryPartitionKey;

import java.util.Objects;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbAsyncTable;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedAsyncClient;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.mapper.StaticTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.DeleteItemEnhancedResponse;
import software.amazon.awssdk.services.dynamodb.model.DeleteTableRequest;
import software.amazon.awssdk.services.dynamodb.model.ReturnConsumedCapacity;
import software.amazon.awssdk.services.dynamodb.model.ReturnValue;

public class AsyncDeleteItemWithResponseTest extends LocalDynamoDbAsyncTestBase {
    private static class Record {
        private Integer id;
        private String stringAttr1;

        private Integer getId() {
            return id;
        }

        private Record setId(Integer id) {
            this.id = id;
            return this;
        }

        private String getStringAttr1() {
            return stringAttr1;
        }

        private Record setStringAttr1(String stringAttr1) {
            this.stringAttr1 = stringAttr1;
            return this;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            Record record = (Record) o;
            return Objects.equals(id, record.id) && Objects.equals(stringAttr1, record.stringAttr1);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, stringAttr1);
        }
    }

    private static final TableSchema<Record> TABLE_SCHEMA =
        StaticTableSchema.builder(Record.class)
                         .newItemSupplier(Record::new)
                         .addAttribute(Integer.class, a -> a.name("id_1")
                                                            .getter(Record::getId)
                                                            .setter(Record::setId)
                                                            .tags(primaryPartitionKey()))
                         .addAttribute(String.class, a -> a.name("stringAttr1")
                                                           .getter(Record::getStringAttr1)
                                                           .setter(Record::setStringAttr1))
                         .build();

    private DynamoDbEnhancedAsyncClient enhancedClient;

    private DynamoDbAsyncTable<Record> mappedTable1;

    @Before
    public void createTable() {
        enhancedClient = DynamoDbEnhancedAsyncClient.builder()
                                                    .dynamoDbClient(getDynamoDbAsyncClient())
                                                    .build();

        mappedTable1 = enhancedClient.table(getConcreteTableName("table-name-1"), TABLE_SCHEMA);

        mappedTable1.createTable(r -> r.provisionedThroughput(getDefaultProvisionedThroughput())).join();
    }

    @After
    public void deleteTable() {
        getDynamoDbAsyncClient().deleteTable(DeleteTableRequest.builder()
                                                               .tableName(getConcreteTableName("table-name-1"))
                                                               .build());
    }

    // Note: DynamoDB local seems to always return the consumed capacity even if not specified on the request. See
    // AsyncDeleteItemWithResponseIntegrationTest for additional testing of this field against the actual service.
    @Test
    public void returnConsumedCapacity_set_consumedCapacityNotNull() {
        Key key = Key.builder().partitionValue(1).build();
        DeleteItemEnhancedResponse<Record> response = mappedTable1.deleteItemWithResponse(r -> r.key(key)
                                                                                                .returnConsumedCapacity(ReturnConsumedCapacity.TOTAL)).join();

        assertThat(response.consumedCapacity()).isNotNull();
    }

    @Test
    public void deleteItem_simpleAndWithResponse_shouldReturnSameAttributes() {
        Record first = new Record().setId(11).setStringAttr1("a");
        mappedTable1.putItem(first).join();
        Record deletedBySimple = mappedTable1.deleteItem(r -> r.key(k -> k.partitionValue(11))).join();
        assertThat(deletedBySimple).isEqualTo(first);
        assertThat(mappedTable1.getItem(r -> r.key(k -> k.partitionValue(11))).join()).isNull();

        Record second = new Record().setId(12).setStringAttr1("b");
        mappedTable1.putItem(second).join();
        DeleteItemEnhancedResponse<Record> response =
            mappedTable1.deleteItemWithResponse(r -> r.key(k -> k.partitionValue(12))).join();
        assertThat(response.attributes()).isEqualTo(second);
        assertThat(mappedTable1.getItem(r -> r.key(k -> k.partitionValue(12))).join()).isNull();
    }

    @Test
    public void deleteItem_withReturnValuesNone_shouldReturnNullAttributes() {
        Record first = new Record().setId(21).setStringAttr1("a");
        mappedTable1.putItem(first).join();

        Record deletedBySimple = mappedTable1.deleteItem(r -> r.key(k -> k.partitionValue(21))
                                                               .returnValues(ReturnValue.NONE)).join();

        assertThat(deletedBySimple).isNull();
        assertThat(mappedTable1.getItem(r -> r.key(k -> k.partitionValue(21))).join()).isNull();

        Record second = new Record().setId(22).setStringAttr1("b");
        mappedTable1.putItem(second).join();

        DeleteItemEnhancedResponse<Record> response =
            mappedTable1.deleteItemWithResponse(r -> r.key(k -> k.partitionValue(22))
                                                      .returnValues(ReturnValue.NONE)).join();

        assertThat(response.attributes()).isNull();
        assertThat(mappedTable1.getItem(r -> r.key(k -> k.partitionValue(22))).join()).isNull();
    }
}
