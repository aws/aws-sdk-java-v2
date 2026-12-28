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

package software.amazon.awssdk.enhanced.dynamodb.internal.operations;

import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.enhanced.dynamodb.AttributeValueType;
import software.amazon.awssdk.enhanced.dynamodb.TableMetadata;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.document.EnhancedDocument;
import software.amazon.awssdk.enhanced.dynamodb.model.IgnoreNullsMode;
import software.amazon.awssdk.enhanced.dynamodb.model.UpdateItemEnhancedRequest;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import software.amazon.awssdk.utils.ImmutableMap;

class UpdateItemOperationNestedPathTest {
    private static final TableSchema<EnhancedDocument> SCHEMA =
        TableSchema.documentSchemaBuilder()
                   .addIndexPartitionKey(TableMetadata.primaryIndexName(), "id", AttributeValueType.S)
                   .build();
    private static final AttributeValue VALUE = AttributeValue.fromS("new");

    @Test
    void generateRequest_whenTopLevelMapNameOverlapsReservedMarker_rejectsPath() {
        assertThatThrownBy(() -> generateRequest("p_NESTED_ATTR_UPDATE", singletonMap("once", VALUE)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("overlaps the reserved marker")
            .hasMessageContaining("p_NESTED_ATTR_UPDATE");
    }

    @Test
    void generateRequest_whenNestedMapNameOverlapsReservedMarker_rejectsPath() {
        AttributeValue childMap = AttributeValue.fromM(singletonMap("once", VALUE));

        assertThatThrownBy(() -> generateRequest("p", singletonMap("child_NESTED_ATTR_UPDATE", childMap)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("overlaps the reserved marker")
            .hasMessageContaining("child_NESTED_ATTR_UPDATE");
    }

    @Test
    void generateRequest_whenPartialMarkersAreUnambiguous_preservesSegmentNames() {
        AttributeValue childMap = AttributeValue.fromM(singletonMap("once_NESTED_ATTR_UPDATE", VALUE));

        UpdateItemRequest request = generateRequest("p", singletonMap("NESTED_ATTR_UPDATE", childMap));

        assertThat(request.updateExpression())
            .contains("#AMZN_MAPPED_p.#AMZN_MAPPED_NESTED_ATTR_UPDATE.#AMZN_MAPPED_once_NESTED_ATTR_UPDATE =");
        assertThat(request.expressionAttributeNames()).containsExactlyInAnyOrderEntriesOf(
            ImmutableMap.of("#AMZN_MAPPED_p", "p",
                            "#AMZN_MAPPED_NESTED_ATTR_UPDATE", "NESTED_ATTR_UPDATE",
                            "#AMZN_MAPPED_once_NESTED_ATTR_UPDATE", "once_NESTED_ATTR_UPDATE"));
    }

    private static UpdateItemRequest generateRequest(String mapName, Map<String, AttributeValue> entries) {
        EnhancedDocument item = EnhancedDocument.fromAttributeValueMap(
            ImmutableMap.of("id", AttributeValue.fromS("1"), mapName, AttributeValue.fromM(entries)));
        UpdateItemEnhancedRequest<EnhancedDocument> request =
            UpdateItemEnhancedRequest.builder(EnhancedDocument.class)
                                     .item(item)
                                     .ignoreNullsMode(IgnoreNullsMode.SCALAR_ONLY)
                                     .build();
        return UpdateItemOperation.create(request).generateRequest(SCHEMA, DefaultOperationContext.create("table"), null);
    }
}
