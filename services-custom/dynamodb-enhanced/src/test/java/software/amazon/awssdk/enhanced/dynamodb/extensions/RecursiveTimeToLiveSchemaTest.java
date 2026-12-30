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

package software.amazon.awssdk.enhanced.dynamodb.extensions;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.extensions.annotations.DynamoDbTimeToLiveAttribute;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbImmutable;

public class RecursiveTimeToLiveSchemaTest {
    @Test
    void fromBean_withRecursiveTtlDocument_rejectsSchema() {
        assertThatThrownBy(() -> TableSchema.fromBean(Node.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not supported on nested document attributes");
    }

    @Test
    void fromImmutableClass_withRecursiveTtlDocument_rejectsSchema() {
        assertThatThrownBy(() -> TableSchema.fromImmutableClass(ImmutableNode.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not supported on nested document attributes");
    }

    @DynamoDbBean
    public static class Node {
        private Long ttl;
        private Node child;

        @DynamoDbTimeToLiveAttribute
        public Long getTtl() {
            return ttl;
        }

        public void setTtl(Long ttl) {
            this.ttl = ttl;
        }

        public Node getChild() {
            return child;
        }

        public void setChild(Node child) {
            this.child = child;
        }
    }

    @DynamoDbImmutable(builder = ImmutableNode.Builder.class)
    public static class ImmutableNode {
        private final Long ttl;
        private final ImmutableNode child;

        private ImmutableNode(Builder builder) {
            this.ttl = builder.ttl;
            this.child = builder.child;
        }

        @DynamoDbTimeToLiveAttribute
        public Long ttl() {
            return ttl;
        }

        public ImmutableNode child() {
            return child;
        }

        public static final class Builder {
            private Long ttl;
            private ImmutableNode child;

            public Builder ttl(Long ttl) {
                this.ttl = ttl;
                return this;
            }

            public Builder child(ImmutableNode child) {
                this.child = child;
                return this;
            }

            public ImmutableNode build() {
                return new ImmutableNode(this);
            }
        }
    }
}
