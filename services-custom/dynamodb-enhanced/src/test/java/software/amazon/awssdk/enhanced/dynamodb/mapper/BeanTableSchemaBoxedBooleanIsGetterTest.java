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

import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbAttribute;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Kotlin compiles a property such as {@code var isFoo: Boolean?} to {@code Boolean isFoo()} and {@code setFoo(Boolean)}.
 * The JavaBeans introspector only treats an "is" method as a getter when it returns the primitive boolean, so these
 * beans need to be handled by the schema itself.
 */
public class BeanTableSchemaBoxedBooleanIsGetterTest {

    @Test
    public void boxedBooleanWithIsGetter_isMappedAsAnAttribute() {
        TableSchema<BoxedBooleanBean> schema = TableSchema.fromBean(BoxedBooleanBean.class);

        assertThat(schema.attributeNames()).containsExactlyInAnyOrder("id", "foo");
    }

    @Test
    public void boxedBooleanWithIsGetter_roundTripsThroughItemToMap() {
        TableSchema<BoxedBooleanBean> schema = TableSchema.fromBean(BoxedBooleanBean.class);
        BoxedBooleanBean bean = new BoxedBooleanBean();
        bean.setId("1");
        bean.setFoo(Boolean.TRUE);

        Map<String, AttributeValue> item = schema.itemToMap(bean, true);

        assertThat(item.get("foo").bool()).isTrue();
        assertThat(schema.mapToItem(item).isFoo()).isTrue();
    }

    @Test
    public void primitiveBooleanWithIsGetter_isStillMapped() {
        TableSchema<PrimitiveBooleanBean> schema = TableSchema.fromBean(PrimitiveBooleanBean.class);

        assertThat(schema.attributeNames()).containsExactlyInAnyOrder("id", "foo");
    }

    @Test
    public void boxedBooleanWithIsGetterAndNoSetter_isStillIgnored() {
        TableSchema<NoSetterBean> schema = TableSchema.fromBean(NoSetterBean.class);

        assertThat(schema.attributeNames()).containsExactly("id");
    }

    @Test
    public void annotatedBoxedBooleanWithIsGetter_usesTheAttributeNameAndKeepsNullAndFalse() {
        TableSchema<AnnotatedBoxedBooleanBean> schema = TableSchema.fromBean(AnnotatedBoxedBooleanBean.class);
        assertThat(schema.attributeNames()).containsExactlyInAnyOrder("id", "isFoo");

        for (Boolean value : new Boolean[] {Boolean.TRUE, Boolean.FALSE, null}) {
            AnnotatedBoxedBooleanBean bean = new AnnotatedBoxedBooleanBean();
            bean.setId("1");
            bean.setFoo(value);

            Map<String, AttributeValue> item = schema.itemToMap(bean, false);

            assertThat(schema.mapToItem(item).isFoo()).isEqualTo(value);
        }
    }

    @Test
    public void staticBooleanIsMethod_isNotUsedAsGetter() {
        TableSchema<StaticIsBean> schema = TableSchema.fromBean(StaticIsBean.class);

        assertThat(schema.attributeNames()).containsExactly("id");
    }

    @DynamoDbBean
    public static class AnnotatedBoxedBooleanBean {
        private String id;
        private Boolean foo;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        @DynamoDbAttribute("isFoo")
        public Boolean isFoo() {
            return foo;
        }

        public void setFoo(Boolean foo) {
            this.foo = foo;
        }
    }

    @DynamoDbBean
    public static class StaticIsBean {
        private String id;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public static Boolean isFoo() {
            return Boolean.TRUE;
        }

        public void setFoo(Boolean foo) {
        }
    }

    @DynamoDbBean
    public static class BoxedBooleanBean {
        private String id;
        private Boolean foo;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public Boolean isFoo() {
            return foo;
        }

        public void setFoo(Boolean foo) {
            this.foo = foo;
        }
    }

    @DynamoDbBean
    public static class PrimitiveBooleanBean {
        private String id;
        private boolean foo;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public boolean isFoo() {
            return foo;
        }

        public void setFoo(boolean foo) {
            this.foo = foo;
        }
    }

    @DynamoDbBean
    public static class NoSetterBean {
        private String id;

        @DynamoDbPartitionKey
        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public Boolean isFoo() {
            return Boolean.TRUE;
        }
    }
}
