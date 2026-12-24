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

import static software.amazon.awssdk.enhanced.dynamodb.mapper.StaticAttributeTags.primaryPartitionKey;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClientExtension;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbExtensionContext;
import software.amazon.awssdk.enhanced.dynamodb.Expression;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.extensions.WriteModification;
import software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.OptimisticLockingDeleteModels.BeanOptIn;
import software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.OptimisticLockingDeleteModels.BeanWithBeanChild;
import software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.OptimisticLockingDeleteModels.BeanWithImmutableChild;
import software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.OptimisticLockingDeleteModels.FlatCity;
import software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.OptimisticLockingDeleteModels.FlatParent;
import software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.OptimisticLockingDeleteModels.ImmutableWithBeanChild;
import software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.OptimisticLockingDeleteModels.NestedBean;
import software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.OptimisticLockingDeleteModels.NestedImmutable;
import software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.OptimisticLockingDeleteModels.TimestampVersionBean;
import software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.OptimisticLockingDeleteModels.UuidVersionBean;
import software.amazon.awssdk.enhanced.dynamodb.functionaltests.models.OptimisticLockingDeleteModels.VersionCounter;
import software.amazon.awssdk.enhanced.dynamodb.mapper.StaticAttributeTag;
import software.amazon.awssdk.enhanced.dynamodb.mapper.StaticTableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.TransactDeleteItemEnhancedRequest;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Shared fixtures for optimistic-locking delete coverage tests (sync and async).
 */
final class OptimisticLockingDeleteFixtures {

    static final String CONDITIONAL_FAILURE = "The conditional request failed";

    private OptimisticLockingDeleteFixtures() {
    }

    static TableSchema<VersionCounter> versionSchema(StaticAttributeTag versionTag) {
        return StaticTableSchema.builder(VersionCounter.class)
                                .newItemSupplier(VersionCounter::new)
                                .addAttribute(String.class, a -> a.name("id")
                                                                  .getter(VersionCounter::getId)
                                                                  .setter(VersionCounter::setId)
                                                                  .tags(primaryPartitionKey()))
                                .addAttribute(Long.class, a -> a.name("version")
                                                                .getter(VersionCounter::getVersion)
                                                                .setter(VersionCounter::setVersion)
                                                                .tags(versionTag))
                                .build();
    }

    static Key key(String id) {
        return Key.builder().partitionValue(id).build();
    }

    static AttributeValue versionValue(Number version) {
        return AttributeValue.fromN(version.toString());
    }

    static Expression noteEquals(String note) {
        return Expression.builder()
                         .expression("#note = :note")
                         .expressionNames(Collections.singletonMap("#note", "note"))
                         .expressionValues(Collections.singletonMap(":note", AttributeValue.fromS(note)))
                         .build();
    }

    static BeanOptIn bean(String id, Integer version) {
        BeanOptIn item = new BeanOptIn();
        item.setId(id);
        item.setVersion(version);
        return item;
    }

    static VersionCounter counter(String id, Long version) {
        VersionCounter item = new VersionCounter();
        item.setId(id);
        item.setVersion(version);
        return item;
    }

    static Map<String, AttributeValue> customItem(String id) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("pk", AttributeValue.fromS(id));
        item.put("note", AttributeValue.fromS("custom"));
        return item;
    }

    static NestedBean nestedBean(String city) {
        if (city == null) {
            return null;
        }
        NestedBean child = new NestedBean();
        child.setCity(city);
        return child;
    }

    static BeanWithBeanChild beanChild(String id, Integer version, String city) {
        BeanWithBeanChild item = new BeanWithBeanChild();
        item.setId(id);
        item.setVersion(version);
        item.setChild(nestedBean(city));
        return item;
    }

    static BeanWithImmutableChild immutableChild(String id, Integer version, String city) {
        BeanWithImmutableChild item = new BeanWithImmutableChild();
        item.setId(id);
        item.setVersion(version);
        if (city != null) {
            item.setChild(NestedImmutable.builder().city(city).build());
        }
        return item;
    }

    static ImmutableWithBeanChild immutableParent(String id, Integer version, String city) {
        return ImmutableWithBeanChild.builder()
                                     .id(id)
                                     .version(version)
                                     .child(nestedBean(city))
                                     .build();
    }

    static FlatParent flat(String id, Integer version, String city) {
        FlatParent item = new FlatParent();
        item.setId(id);
        item.setVersion(version);
        if (city != null) {
            FlatCity payload = new FlatCity();
            payload.setCity(city);
            item.setPayload(payload);
        }
        return item;
    }

    static TimestampVersionBean timestampItem(String id) {
        TimestampVersionBean item = new TimestampVersionBean();
        item.setId(id);
        item.setNote("original");
        return item;
    }

    static UuidVersionBean uuidItem(String id) {
        UuidVersionBean item = new UuidVersionBean();
        item.setId(id);
        item.setNote("original");
        return item;
    }

    static TransactDeleteItemEnhancedRequest lockedDelete(BeanOptIn saved) {
        return TransactDeleteItemEnhancedRequest.builder()
                                                .key(key(saved.getId()))
                                                .optimisticLocking(versionValue(saved.getVersion()), "version")
                                                .build();
    }

    static final class RecordingExtension implements DynamoDbEnhancedClientExtension {
        int beforeWriteCalls;

        @Override
        public WriteModification beforeWrite(DynamoDbExtensionContext.BeforeWrite context) {
            beforeWriteCalls++;
            return WriteModification.builder().build();
        }
    }
}
