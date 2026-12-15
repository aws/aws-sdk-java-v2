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

package software.amazon.awssdk.enhanced.dynamodb.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.BDDAssertions.entry;
import static software.amazon.awssdk.enhanced.dynamodb.internal.AttributeValues.stringValue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import software.amazon.awssdk.enhanced.dynamodb.Expression;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Verifies the optimistic locking equality and condition expression behavior that {@link DeleteItemEnhancedRequest} and
 * {@link TransactDeleteItemEnhancedRequest} share.
 */
public class OptimisticLockingDeleteRequestEqualityTest {

    @ParameterizedTest
    @EnumSource(DeleteRequestKind.class)
    public void optimisticLockingBuilder_addsVersionConditionExpression(DeleteRequestKind kind) {
        AttributeValue versionValue = AttributeValue.builder().n("1").build();

        DeleteRequestKind.RequestView request =
            kind.builder()
                .key(Key.builder().partitionValue("id").build())
                .optimisticLocking(versionValue, "version")
                .build();

        assertThat(request.conditionExpression()).isNotNull();
        assertThat(request.conditionExpression().expression()).isEqualTo(
            "#AMZN_MAPPED_version = :AMZN_MAPPED_version");
        assertThat(request.conditionExpression().expressionNames()).containsExactly(
            entry("#AMZN_MAPPED_version", "version"));
        assertThat(request.conditionExpression().expressionValues()).containsExactly(
            entry(":AMZN_MAPPED_version", versionValue));
    }

    @ParameterizedTest
    @EnumSource(DeleteRequestKind.class)
    public void equals_andHashCode_includeVersionCondition(DeleteRequestKind kind) {
        Key key = Key.builder().partitionValue("id").build();
        AttributeValue versionValue = AttributeValue.builder().n("1").build();

        DeleteRequestKind.RequestView withVersion =
            kind.builder().key(key).optimisticLocking(versionValue, "version").build();
        DeleteRequestKind.RequestView sameWithVersion =
            kind.builder().key(key).optimisticLocking(versionValue, "version").build();
        DeleteRequestKind.RequestView withoutVersion = kind.builder().key(key).build();
        DeleteRequestKind.RequestView otherVersion =
            kind.builder()
                .key(key)
                .optimisticLocking(AttributeValue.builder().n("2").build(), "version")
                .build();

        assertThat(withVersion).isEqualTo(sameWithVersion);
        assertThat(withVersion.hashCode()).isEqualTo(sameWithVersion.hashCode());
        assertThat(withVersion).isEqualTo(withVersion.toBuilder().build());
        assertThat(withVersion).isNotEqualTo(withoutVersion);
        assertThat(withVersion.hashCode()).isNotEqualTo(withoutVersion.hashCode());
        assertThat(withVersion).isNotEqualTo(otherVersion);
    }

    @ParameterizedTest
    @EnumSource(DeleteRequestKind.class)
    public void equals_optimisticLockingVsMergedConditionExpression_notEqual(DeleteRequestKind kind) {
        Key key = Key.builder().partitionValue("id").build();
        AttributeValue versionValue = AttributeValue.builder().n("1").build();

        DeleteRequestKind.RequestView viaOptimisticLocking =
            kind.builder().key(key).optimisticLocking(versionValue, "version").build();

        DeleteRequestKind.RequestView viaMergedCondition =
            kind.builder()
                .key(key)
                .conditionExpression(viaOptimisticLocking.conditionExpression())
                .build();

        assertThat(viaOptimisticLocking.conditionExpression()).isEqualTo(viaMergedCondition.conditionExpression());
        assertThat(viaOptimisticLocking).isNotEqualTo(viaMergedCondition);
        assertThat(viaOptimisticLocking.hashCode()).isNotEqualTo(viaMergedCondition.hashCode());
    }

    @ParameterizedTest
    @EnumSource(DeleteRequestKind.class)
    public void conditionExpression_returnsCachedMergedInstance(DeleteRequestKind kind) {
        Key key = Key.builder().partitionValue("id").build();
        Expression callerCondition = Expression.builder()
                                               .expression("#note = :note")
                                               .putExpressionName("#note", "note")
                                               .putExpressionValue(":note", stringValue("keep"))
                                               .build();
        AttributeValue versionValue = AttributeValue.builder().n("1").build();

        DeleteRequestKind.RequestView request =
            kind.builder()
                .key(key)
                .conditionExpression(callerCondition)
                .optimisticLocking(versionValue, "version")
                .build();

        Expression first = request.conditionExpression();
        Expression second = request.conditionExpression();
        assertThat(first).isEqualTo(second);
        assertThat(first).isSameAs(second);
        assertThat(first.expression()).isEqualTo("(#note = :note) AND (#AMZN_MAPPED_version = :AMZN_MAPPED_version)");

        DeleteRequestKind.RequestView rebuilt = request.toBuilder().build();
        assertThat(rebuilt.conditionExpression().expression()).isEqualTo(first.expression());
        assertThat(rebuilt).isEqualTo(request);
    }
}
