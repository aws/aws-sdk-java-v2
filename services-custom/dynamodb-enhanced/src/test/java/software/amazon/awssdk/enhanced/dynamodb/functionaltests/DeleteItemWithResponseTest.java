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
import static software.amazon.awssdk.enhanced.dynamodb.mapper.StaticAttributeTags.primaryPartitionKey;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.EnhancedType;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.mapper.StaticTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.DeleteItemEnhancedResponse;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.DeleteTableRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.ReturnConsumedCapacity;
import software.amazon.awssdk.services.dynamodb.model.ReturnValue;

public class DeleteItemWithResponseTest extends LocalDynamoDbSyncTestBase {
    private static class Record {
        private Integer id;
        private String stringAttr1;
        private Map<String, String> mapAttr;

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

        private Map<String, String> getMapAttr() {
            return mapAttr;
        }

        private Record setMapAttr(Map<String, String> mapAttr) {
            this.mapAttr = mapAttr;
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
            return Objects.equals(id, record.id)
                   && Objects.equals(stringAttr1, record.stringAttr1)
                   && Objects.equals(mapAttr, record.mapAttr);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, stringAttr1, mapAttr);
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
                         .addAttribute(EnhancedType.mapOf(String.class, String.class),
                                       a -> a.name("mapAttr")
                                             .getter(Record::getMapAttr)
                                             .setter(Record::setMapAttr))
                         .build();

    private DynamoDbEnhancedClient enhancedClient;

    private DynamoDbTable<Record> mappedTable1;

    @Before
    public void createTable() {
        enhancedClient = DynamoDbEnhancedClient.builder()
                                               .dynamoDbClient(getDynamoDbClient())
                                               .build();

        mappedTable1 = enhancedClient.table(getConcreteTableName("table-name-1"), TABLE_SCHEMA);

        mappedTable1.createTable(r -> r.provisionedThroughput(getDefaultProvisionedThroughput()));
    }

    @After
    public void deleteTable() {
        getDynamoDbClient().deleteTable(DeleteTableRequest.builder()
                                                          .tableName(getConcreteTableName("table-name-1"))
                                                          .build());
    }

    // Note: DynamoDB local seems to always return the consumed capacity even if not specified on the request. See
    // AsyncDeleteItemWithResponseIntegrationTest for additional testing of this field against the actual service.
    @Test
    public void returnConsumedCapacity_set_consumedCapacityNotNull() {
        Key key = Key.builder().partitionValue(1).build();
        DeleteItemEnhancedResponse<Record> response = mappedTable1.deleteItemWithResponse(r -> r.key(key)
                                                                                                .returnConsumedCapacity(ReturnConsumedCapacity.TOTAL));

        assertThat(response.consumedCapacity()).isNotNull();
    }

    @Test
    public void deleteItem_simpleAndWithResponse_shouldReturnSameAttributes() {
        Record first = new Record().setId(11).setStringAttr1("a");
        mappedTable1.putItem(first);
        Record deletedBySimple = mappedTable1.deleteItem(r -> r.key(k -> k.partitionValue(11)));
        assertThat(deletedBySimple).isEqualTo(first);
        assertThat(mappedTable1.getItem(r -> r.key(k -> k.partitionValue(11)))).isNull();

        Record second = new Record().setId(12).setStringAttr1("b");
        mappedTable1.putItem(second);
        DeleteItemEnhancedResponse<Record> response =
            mappedTable1.deleteItemWithResponse(r -> r.key(k -> k.partitionValue(12)));
        assertThat(response.attributes()).isEqualTo(second);
        assertThat(mappedTable1.getItem(r -> r.key(k -> k.partitionValue(12)))).isNull();
    }

    @Test
    public void deleteItem_withReturnValuesNone_shouldReturnNullAttributes() {
        Record first = new Record().setId(21).setStringAttr1("a");
        mappedTable1.putItem(first);

        Record deletedBySimple = mappedTable1.deleteItem(r -> r.key(k -> k.partitionValue(21))
                                                               .returnValues(ReturnValue.NONE));

        assertThat(deletedBySimple).isNull();
        assertThat(mappedTable1.getItem(r -> r.key(k -> k.partitionValue(21)))).isNull();

        Record second = new Record().setId(22).setStringAttr1("b");
        mappedTable1.putItem(second);

        DeleteItemEnhancedResponse<Record> response =
            mappedTable1.deleteItemWithResponse(r -> r.key(k -> k.partitionValue(22))
                                                      .returnValues(ReturnValue.NONE));

        assertThat(response.attributes()).isNull();
        assertThat(mappedTable1.getItem(r -> r.key(k -> k.partitionValue(22)))).isNull();
    }

    @Test
    public void deleteItem_withIncompatibleAttributeAndDefaultReturnValues_shouldDeleteAndThrowMappingException() {
        int id = 31;
        putItemWithIncompatibleAttribute(id);

        assertThatThrownBy(() -> mappedTable1.deleteItem(r -> r.key(k -> k.partitionValue(id))))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("MapAttributeConverter cannot convert an attribute of type B");

        assertThat(mappedTable1.getItem(r -> r.key(k -> k.partitionValue(id)))).isNull();
    }

    @Test
    public void deleteItem_withIncompatibleAttributeAndReturnValuesNone_shouldDeleteWithoutMapping() {
        int id = 32;
        putItemWithIncompatibleAttribute(id);

        Record deleted = mappedTable1.deleteItem(r -> r.key(k -> k.partitionValue(id))
                                                       .returnValues(ReturnValue.NONE));

        assertThat(deleted).isNull();
        assertThat(mappedTable1.getItem(r -> r.key(k -> k.partitionValue(id)))).isNull();
    }

    private void putItemWithIncompatibleAttribute(int id) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("id_1", AttributeValue.builder().n(Integer.toString(id)).build());
        item.put("mapAttr", AttributeValue.builder().b(SdkBytes.fromUtf8String("not-a-map")).build());

        getDynamoDbClient().putItem(PutItemRequest.builder()
                                                  .tableName(mappedTable1.tableName())
                                                  .item(item)
                                                  .build());
    }
}
