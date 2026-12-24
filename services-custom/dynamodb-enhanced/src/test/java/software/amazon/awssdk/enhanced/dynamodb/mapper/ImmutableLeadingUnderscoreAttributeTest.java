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

package software.amazon.awssdk.enhanced.dynamodb.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.enhanced.dynamodb.internal.AttributeValues.stringValue;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.junit.After;
import org.junit.Test;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbAttribute;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbImmutable;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Schema-level coverage for issue #5589 underscore getters. Fluent and legacy underscore pairings round-trip the
 * matched attribute name; {@code @DynamoDbAttribute} pins a stable stored name. Dollar-sign getter matching is
 * covered in {@code ImmutableIntrospectorTest} only (no separate schema round-trips here).
 */
public class ImmutableLeadingUnderscoreAttributeTest {

    private static final String ID = "id-1";
    private static final String KEY_VALUE = "key-value";

    @After
    public void tearDown() {
        ImmutableTableSchema.clearSchemaCache();
        BeanTableSchema.clearSchemaCache();
    }

    @Test
    public void underscoreImmutable_fromClass_roundTripsExactAttributeName() {
        assertImmutableRoundTrip(UnderscoreImmutable.builder()
                                                    .id(ID)
                                                    .__encryption_keyId(KEY_VALUE)
                                                    .build(),
                                 "__encryption_keyId");
    }

    @Test
    public void underscoreImmutable_legacyBuilderNamedLikeGetter_roundTripsExactAttributeName() {
        assertImmutableRoundTrip(LegacyUnderscoreImmutable.builder()
                                                          .id(ID)
                                                          .get__encryption_keyId(KEY_VALUE)
                                                          .build(),
                                 "get__encryption_keyId");
    }

    @Test
    public void underscoreBean_control_roundTripsExactAttributeName() {
        TableSchema<UnderscoreBean> schema = TableSchema.fromBean(UnderscoreBean.class);

        UnderscoreBean item = new UnderscoreBean();
        item.setId(ID);
        item.set__encryption_keyId(KEY_VALUE);

        assertThat(schema.attributeNames()).containsExactlyInAnyOrder("id", "__encryption_keyId");
        Map<String, AttributeValue> itemMap = schema.itemToMap(item, true);
        assertThat(itemMap).containsOnlyKeys("id", "__encryption_keyId");
        assertThat(itemMap.get("__encryption_keyId")).isEqualTo(stringValue(KEY_VALUE));

        UnderscoreBean roundTripped = schema.mapToItem(itemMap);
        assertThat(roundTripped.getId()).isEqualTo(ID);
        assertThat(roundTripped.get__encryption_keyId()).isEqualTo(KEY_VALUE);
    }

    @Test
    public void underscoreImmutable_dynamoDbAttribute_pinsStoredNameDespiteFluentBuilder() {
        TableSchema<PinnedUnderscoreImmutable> schema = TableSchema.fromClass(PinnedUnderscoreImmutable.class);

        assertThat(schema.attributeNames()).containsExactlyInAnyOrder("id", "pinned_encryption_key");
        assertThat(schema.attributeNames()).doesNotContain("__encryption_keyId", "get__encryption_keyId");

        PinnedUnderscoreImmutable item = PinnedUnderscoreImmutable.builder()
                                                                  .id(ID)
                                                                  .__encryption_keyId(KEY_VALUE)
                                                                  .build();

        Map<String, AttributeValue> itemMap = schema.itemToMap(item, true);
        assertThat(itemMap).containsOnlyKeys("id", "pinned_encryption_key");
        assertThat(itemMap.get("pinned_encryption_key")).isEqualTo(stringValue(KEY_VALUE));

        Map<String, AttributeValue> wrongNameMap = new HashMap<>();
        wrongNameMap.put("id", stringValue(ID));
        wrongNameMap.put("__encryption_keyId", stringValue(KEY_VALUE));
        assertThat(schema.mapToItem(wrongNameMap).get__encryption_keyId()).isNull();

        assertThat(schema.mapToItem(itemMap)).isEqualTo(item);
    }

    private static <T> void assertImmutableRoundTrip(T item, String attributeName) {
        @SuppressWarnings("unchecked")
        TableSchema<T> schema = TableSchema.fromClass((Class<T>) item.getClass());

        assertThat(schema.attributeNames()).containsExactlyInAnyOrder("id", attributeName);

        Map<String, AttributeValue> itemMap = schema.itemToMap(item, true);
        assertThat(itemMap).containsOnlyKeys("id", attributeName);
        assertThat(itemMap.get("id")).isEqualTo(stringValue(ID));
        assertThat(itemMap.get(attributeName)).isEqualTo(stringValue(KEY_VALUE));
        assertThat(schema.mapToItem(itemMap)).isEqualTo(item);
    }

    /**
     * Handwritten Lombok-equivalent for field {@code __encryption_keyId}.
     */
    @DynamoDbImmutable(builder = UnderscoreImmutable.Builder.class)
    public static final class UnderscoreImmutable {
        private final String id;
        private final String __encryption_keyId;

        private UnderscoreImmutable(Builder b) {
            this.id = b.id;
            this.__encryption_keyId = b.__encryption_keyId;
        }

        public static Builder builder() {
            return new Builder();
        }

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public String get__encryption_keyId() {
            return __encryption_keyId;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            UnderscoreImmutable that = (UnderscoreImmutable) o;
            return Objects.equals(id, that.id) && Objects.equals(__encryption_keyId, that.__encryption_keyId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, __encryption_keyId);
        }

        public static final class Builder {
            private String id;
            private String __encryption_keyId;

            public Builder id(String id) {
                this.id = id;
                return this;
            }

            public Builder __encryption_keyId(String encryptionKeyId) {
                this.__encryption_keyId = encryptionKeyId;
                return this;
            }

            public UnderscoreImmutable build() {
                return new UnderscoreImmutable(this);
            }
        }
    }

    @DynamoDbBean
    public static class UnderscoreBean {
        private String id;
        private String __encryption_keyId;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String get__encryption_keyId() {
            return __encryption_keyId;
        }

        public void set__encryption_keyId(String encryptionKeyId) {
            this.__encryption_keyId = encryptionKeyId;
        }
    }

    /**
     * Legacy pairing: getter {@code get__encryption_keyId()} with builder method also named
     * {@code get__encryption_keyId(...)}. Property and attribute remain {@code get__encryption_keyId}.
     */
    @DynamoDbImmutable(builder = LegacyUnderscoreImmutable.Builder.class)
    public static final class LegacyUnderscoreImmutable {
        private final String id;
        private final String encryptionKeyId;

        private LegacyUnderscoreImmutable(Builder b) {
            this.id = b.id;
            this.encryptionKeyId = b.encryptionKeyId;
        }

        public static Builder builder() {
            return new Builder();
        }

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public String get__encryption_keyId() {
            return encryptionKeyId;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            LegacyUnderscoreImmutable that = (LegacyUnderscoreImmutable) o;
            return Objects.equals(id, that.id) && Objects.equals(encryptionKeyId, that.encryptionKeyId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, encryptionKeyId);
        }

        public static final class Builder {
            private String id;
            private String encryptionKeyId;

            public Builder id(String id) {
                this.id = id;
                return this;
            }

            public Builder get__encryption_keyId(String encryptionKeyId) {
                this.encryptionKeyId = encryptionKeyId;
                return this;
            }

            public LegacyUnderscoreImmutable build() {
                return new LegacyUnderscoreImmutable(this);
            }
        }
    }

    /**
     * Fluent builder {@code __encryption_keyId(...)} would normally store attribute {@code __encryption_keyId};
     * {@code @DynamoDbAttribute} pins a stable stored name instead.
     */
    @DynamoDbImmutable(builder = PinnedUnderscoreImmutable.Builder.class)
    public static final class PinnedUnderscoreImmutable {
        private final String id;
        private final String __encryption_keyId;

        private PinnedUnderscoreImmutable(Builder b) {
            this.id = b.id;
            this.__encryption_keyId = b.__encryption_keyId;
        }

        public static Builder builder() {
            return new Builder();
        }

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        @DynamoDbAttribute("pinned_encryption_key")
        public String get__encryption_keyId() {
            return __encryption_keyId;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            PinnedUnderscoreImmutable that = (PinnedUnderscoreImmutable) o;
            return Objects.equals(id, that.id) && Objects.equals(__encryption_keyId, that.__encryption_keyId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, __encryption_keyId);
        }

        public static final class Builder {
            private String id;
            private String __encryption_keyId;

            public Builder id(String id) {
                this.id = id;
                return this;
            }

            public Builder __encryption_keyId(String encryptionKeyId) {
                this.__encryption_keyId = encryptionKeyId;
                return this;
            }

            public PinnedUnderscoreImmutable build() {
                return new PinnedUnderscoreImmutable(this);
            }
        }
    }
}
