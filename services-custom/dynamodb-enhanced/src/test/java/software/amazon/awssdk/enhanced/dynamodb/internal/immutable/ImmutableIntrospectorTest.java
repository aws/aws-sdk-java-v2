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

package software.amazon.awssdk.enhanced.dynamodb.internal.immutable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.beans.Transient;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExpectedException;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbIgnore;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbImmutable;

public class ImmutableIntrospectorTest {
    @Rule
    public ExpectedException exception = ExpectedException.none();

    @DynamoDbImmutable(builder = SimpleImmutableMixedStyle.Builder.class)
    private static final class SimpleImmutableMixedStyle {
        public String getAttribute1() {
            throw new UnsupportedOperationException();
        }

        public Integer attribute2() {
            throw new UnsupportedOperationException();
        }

        public Boolean isAttribute3() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public void setAttribute1(String attribute1) {
                throw new UnsupportedOperationException();
            }

            public Builder attribute2(Integer attribute2) {
                throw new UnsupportedOperationException();
            }

            public Void setAttribute3(Boolean attribute3) {
                throw new UnsupportedOperationException();
            }

            public SimpleImmutableMixedStyle build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void simpleImmutableMixedStyle() {
        ImmutableInfo<SimpleImmutableMixedStyle> immutableInfo =
            ImmutableIntrospector.getImmutableInfo(SimpleImmutableMixedStyle.class);

        assertThat(immutableInfo.immutableClass()).isSameAs(SimpleImmutableMixedStyle.class);
        assertThat(immutableInfo.builderClass()).isSameAs(SimpleImmutableMixedStyle.Builder.class);
        assertThat(immutableInfo.buildMethod().getReturnType()).isSameAs(SimpleImmutableMixedStyle.class);
        assertThat(immutableInfo.buildMethod().getParameterCount()).isZero();
        assertThat(immutableInfo.staticBuilderMethod()).isNotPresent();
        assertThat(immutableInfo.propertyDescriptors()).hasSize(3);
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("attribute1");
            assertThat(p.getter().getParameterCount()).isZero();
            assertThat(p.getter().getReturnType()).isSameAs(String.class);
            assertThat(p.setter().getParameterCount()).isEqualTo(1);
            assertThat(p.setter().getParameterTypes()[0]).isSameAs(String.class);
        });
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("attribute2");
            assertThat(p.getter().getParameterCount()).isZero();
            assertThat(p.getter().getReturnType()).isSameAs(Integer.class);
            assertThat(p.setter().getParameterCount()).isEqualTo(1);
            assertThat(p.setter().getParameterTypes()[0]).isSameAs(Integer.class);
        });
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("attribute3");
            assertThat(p.getter().getParameterCount()).isZero();
            assertThat(p.getter().getReturnType()).isSameAs(Boolean.class);
            assertThat(p.setter().getParameterCount()).isEqualTo(1);
            assertThat(p.setter().getParameterTypes()[0]).isSameAs(Boolean.class);
        });
    }

    @DynamoDbImmutable(builder = SimpleImmutableWithPrimitives.Builder.class)
    private static final class SimpleImmutableWithPrimitives {
        public int attribute() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder attribute(int attribute) {
                throw new UnsupportedOperationException();
            }

            public SimpleImmutableWithPrimitives build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void simpleImmutableWithPrimitives() {
        ImmutableInfo<SimpleImmutableWithPrimitives> immutableInfo =
            ImmutableIntrospector.getImmutableInfo(SimpleImmutableWithPrimitives.class);

        assertThat(immutableInfo.immutableClass()).isSameAs(SimpleImmutableWithPrimitives.class);
        assertThat(immutableInfo.builderClass()).isSameAs(SimpleImmutableWithPrimitives.Builder.class);
        assertThat(immutableInfo.buildMethod().getReturnType()).isSameAs(SimpleImmutableWithPrimitives.class);
        assertThat(immutableInfo.buildMethod().getParameterCount()).isZero();
        assertThat(immutableInfo.staticBuilderMethod()).isNotPresent();
        assertThat(immutableInfo.propertyDescriptors()).hasOnlyOneElementSatisfying(p -> {
            assertThat(p.name()).isEqualTo("attribute");
            assertThat(p.getter().getParameterCount()).isZero();
            assertThat(p.getter().getReturnType()).isSameAs(int.class);
            assertThat(p.setter().getParameterCount()).isEqualTo(1);
            assertThat(p.setter().getParameterTypes()[0]).isSameAs(int.class);
        });
    }

    @DynamoDbImmutable(builder = SimpleImmutableWithTrickyNames.Builder.class)
    private static final class SimpleImmutableWithTrickyNames {
        public String isAttribute() {
            throw new UnsupportedOperationException();
        }

        public String getGetAttribute() {
            throw new UnsupportedOperationException();
        }

        public String getSetAttribute() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder isAttribute(String isAttribute) {
                throw new UnsupportedOperationException();
            }

            public Builder getAttribute(String getAttribute) {
                throw new UnsupportedOperationException();
            }

            public Builder setSetAttribute(String setAttribute) {
                throw new UnsupportedOperationException();
            }

            public SimpleImmutableWithTrickyNames build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void simpleImmutableWithTrickyNames() {
        ImmutableInfo<SimpleImmutableWithTrickyNames> immutableInfo =
            ImmutableIntrospector.getImmutableInfo(SimpleImmutableWithTrickyNames.class);

        assertThat(immutableInfo.immutableClass()).isSameAs(SimpleImmutableWithTrickyNames.class);
        assertThat(immutableInfo.builderClass()).isSameAs(SimpleImmutableWithTrickyNames.Builder.class);
        assertThat(immutableInfo.buildMethod().getReturnType()).isSameAs(SimpleImmutableWithTrickyNames.class);
        assertThat(immutableInfo.buildMethod().getParameterCount()).isZero();
        assertThat(immutableInfo.staticBuilderMethod()).isNotPresent();
        assertThat(immutableInfo.propertyDescriptors()).hasSize(3);
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("isAttribute");
            assertThat(p.getter().getParameterCount()).isZero();
            assertThat(p.getter().getReturnType()).isSameAs(String.class);
            assertThat(p.setter().getParameterCount()).isEqualTo(1);
            assertThat(p.setter().getParameterTypes()[0]).isSameAs(String.class);
        });
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("getAttribute");
            assertThat(p.getter().getParameterCount()).isZero();
            assertThat(p.getter().getReturnType()).isSameAs(String.class);
            assertThat(p.setter().getParameterCount()).isEqualTo(1);
            assertThat(p.setter().getParameterTypes()[0]).isSameAs(String.class);
        });
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("setAttribute");
            assertThat(p.getter().getParameterCount()).isZero();
            assertThat(p.getter().getReturnType()).isSameAs(String.class);
            assertThat(p.setter().getParameterCount()).isEqualTo(1);
            assertThat(p.setter().getParameterTypes()[0]).isSameAs(String.class);
        });
    }

    @DynamoDbImmutable(builder = ImmutableWithNoMatchingSetter.Builder.class)
    private static final class ImmutableWithNoMatchingSetter {
        public int rightAttribute() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder wrongAttribute(int attribute) {
                throw new UnsupportedOperationException();
            }

            public ImmutableWithNoMatchingSetter build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithNoMatchingSetter() {
        exception.expect(IllegalArgumentException.class);
        exception.expectMessage("rightAttribute");
        exception.expectMessage("matching setter");
        ImmutableIntrospector.getImmutableInfo(ImmutableWithNoMatchingSetter.class);
    }

    @DynamoDbImmutable(builder = ImmutableWithGetterParams.Builder.class)
    private static final class ImmutableWithGetterParams {
        public int rightAttribute(String illegalParam) {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder rightAttribute(int rightAttribute) {
                throw new UnsupportedOperationException();
            }

            public ImmutableWithGetterParams build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithGetterParams() {
        exception.expect(IllegalArgumentException.class);
        exception.expectMessage("rightAttribute");
        exception.expectMessage("getter");
        exception.expectMessage("parameters");
        ImmutableIntrospector.getImmutableInfo(ImmutableWithGetterParams.class);
    }

    @DynamoDbImmutable(builder = ImmutableWithVoidAttribute.Builder.class)
    private static final class ImmutableWithVoidAttribute {
        public Void rightAttribute() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder rightAttribute(Void rightAttribute) {
                throw new UnsupportedOperationException();
            }

            public ImmutableWithVoidAttribute build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithVoidAttribute() {
        exception.expect(IllegalArgumentException.class);
        exception.expectMessage("rightAttribute");
        exception.expectMessage("getter");
        exception.expectMessage("void");
        ImmutableIntrospector.getImmutableInfo(ImmutableWithVoidAttribute.class);
    }

    @DynamoDbImmutable(builder = ImmutableWithNoMatchingGetter.Builder.class)
    private static final class ImmutableWithNoMatchingGetter {
        public static final class Builder {
            public Builder rightAttribute(int attribute) {
                throw new UnsupportedOperationException();
            }

            public ImmutableWithNoMatchingGetter build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithNoMatchingGetter() {
        exception.expect(IllegalArgumentException.class);
        exception.expectMessage("rightAttribute");
        exception.expectMessage("matching getter");
        ImmutableIntrospector.getImmutableInfo(ImmutableWithNoMatchingGetter.class);
    }

    @DynamoDbImmutable(builder = ImmutableWithNoBuildMethod.Builder.class)
    private static final class ImmutableWithNoBuildMethod {
        public int rightAttribute() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder rightAttribute(int attribute) {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithNoBuildMethod() {
        exception.expect(IllegalArgumentException.class);
        exception.expectMessage("build");
        ImmutableIntrospector.getImmutableInfo(ImmutableWithNoBuildMethod.class);
    }

    @DynamoDbImmutable(builder = ImmutableWithWrongSetter.Builder.class)
    private static final class ImmutableWithWrongSetter {
        public int rightAttribute() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder rightAttribute(String attribute) {
                throw new UnsupportedOperationException();
            }

            public ImmutableWithWrongSetter build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithWrongSetter() {
        exception.expect(IllegalArgumentException.class);
        exception.expectMessage("rightAttribute");
        exception.expectMessage("matching setter");
        ImmutableIntrospector.getImmutableInfo(ImmutableWithWrongSetter.class);
    }

    @DynamoDbImmutable(builder = ImmutableWithWrongBuildType.Builder.class)
    private static final class ImmutableWithWrongBuildType {
        public int rightAttribute() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder rightAttribute(int attribute) {
                throw new UnsupportedOperationException();
            }

            public String build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithWrongBuildType() {
        exception.expect(IllegalArgumentException.class);
        exception.expectMessage("build");
        ImmutableIntrospector.getImmutableInfo(ImmutableWithWrongBuildType.class);
    }

    private static final class ImmutableMissingAnnotation {
        public int rightAttribute() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder rightAttribute(int attribute) {
                throw new UnsupportedOperationException();
            }

            public ImmutableMissingAnnotation build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableMissingAnnotation() {
        exception.expect(IllegalArgumentException.class);
        exception.expectMessage("@DynamoDbImmutable");
        ImmutableIntrospector.getImmutableInfo(ImmutableMissingAnnotation.class);
    }

    @DynamoDbImmutable(builder = SimpleImmutableWithIgnoredGetter.Builder.class)
    private static final class SimpleImmutableWithIgnoredGetter {
        public int attribute() {
            throw new UnsupportedOperationException();
        }

        @DynamoDbIgnore
        public int ignoreMe() {
            throw new UnsupportedOperationException();
        }

        @Transient
        public int ignoreMeToo() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder attribute(int attribute) {
                throw new UnsupportedOperationException();
            }

            public SimpleImmutableWithIgnoredGetter build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void simpleImmutableWithIgnoredGetters() {
        ImmutableInfo<SimpleImmutableWithIgnoredGetter> immutableInfo =
            ImmutableIntrospector.getImmutableInfo(SimpleImmutableWithIgnoredGetter.class);

        assertThat(immutableInfo.immutableClass()).isSameAs(SimpleImmutableWithIgnoredGetter.class);
        assertThat(immutableInfo.builderClass()).isSameAs(SimpleImmutableWithIgnoredGetter.Builder.class);
        assertThat(immutableInfo.buildMethod().getReturnType()).isSameAs(SimpleImmutableWithIgnoredGetter.class);
        assertThat(immutableInfo.buildMethod().getParameterCount()).isZero();
        assertThat(immutableInfo.staticBuilderMethod()).isNotPresent();
        assertThat(immutableInfo.propertyDescriptors()).hasOnlyOneElementSatisfying(p -> {
            assertThat(p.name()).isEqualTo("attribute");
            assertThat(p.getter().getParameterCount()).isZero();
            assertThat(p.getter().getReturnType()).isSameAs(int.class);
            assertThat(p.setter().getParameterCount()).isEqualTo(1);
            assertThat(p.setter().getParameterTypes()[0]).isSameAs(int.class);
        });
    }

    @DynamoDbImmutable(builder = SimpleImmutableWithIgnoredSetter.Builder.class)
    private static final class SimpleImmutableWithIgnoredSetter {
        public int attribute() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder attribute(int attribute) {
                throw new UnsupportedOperationException();
            }

            @DynamoDbIgnore
            public int ignoreMe() {
                throw new UnsupportedOperationException();
            }

            @Transient
            public int ignoreMeToo() {
                throw new UnsupportedOperationException();
            }

            public SimpleImmutableWithIgnoredSetter build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void simpleImmutableWithIgnoredSetter() {
        ImmutableInfo<SimpleImmutableWithIgnoredSetter> immutableInfo =
            ImmutableIntrospector.getImmutableInfo(SimpleImmutableWithIgnoredSetter.class);

        assertThat(immutableInfo.immutableClass()).isSameAs(SimpleImmutableWithIgnoredSetter.class);
        assertThat(immutableInfo.builderClass()).isSameAs(SimpleImmutableWithIgnoredSetter.Builder.class);
        assertThat(immutableInfo.buildMethod().getReturnType()).isSameAs(SimpleImmutableWithIgnoredSetter.class);
        assertThat(immutableInfo.buildMethod().getParameterCount()).isZero();
        assertThat(immutableInfo.staticBuilderMethod()).isNotPresent();
        assertThat(immutableInfo.propertyDescriptors()).hasOnlyOneElementSatisfying(p -> {
            assertThat(p.name()).isEqualTo("attribute");
            assertThat(p.getter().getParameterCount()).isZero();
            assertThat(p.getter().getReturnType()).isSameAs(int.class);
            assertThat(p.setter().getParameterCount()).isEqualTo(1);
            assertThat(p.setter().getParameterTypes()[0]).isSameAs(int.class);
        });
    }

    private static class ExtendedImmutableBase {
        public int baseAttribute() {
            throw new UnsupportedOperationException();
        }

        public static class Builder {
            public Builder baseAttribute(int attribute) {
                throw new UnsupportedOperationException();
            }
        }
    }

    @DynamoDbImmutable(builder = ExtendedImmutable.Builder.class)
    private static final class ExtendedImmutable extends ExtendedImmutableBase {
        public int childAttribute() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder extends ExtendedImmutableBase.Builder {
            public Builder childAttribute(int attribute) {
                throw new UnsupportedOperationException();
            }

            public ExtendedImmutable build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void extendedImmutable() {
        ImmutableInfo<ExtendedImmutable> immutableInfo =
            ImmutableIntrospector.getImmutableInfo(ExtendedImmutable.class);

        assertThat(immutableInfo.immutableClass()).isSameAs(ExtendedImmutable.class);
        assertThat(immutableInfo.builderClass()).isSameAs(ExtendedImmutable.Builder.class);
        assertThat(immutableInfo.buildMethod().getReturnType()).isSameAs(ExtendedImmutable.class);
        assertThat(immutableInfo.buildMethod().getParameterCount()).isZero();
        assertThat(immutableInfo.staticBuilderMethod()).isNotPresent();
        assertThat(immutableInfo.propertyDescriptors()).hasSize(2);
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("baseAttribute");
            assertThat(p.getter().getParameterCount()).isZero();
            assertThat(p.getter().getReturnType()).isSameAs(int.class);
            assertThat(p.setter().getParameterCount()).isEqualTo(1);
            assertThat(p.setter().getParameterTypes()[0]).isSameAs(int.class);
        });
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("childAttribute");
            assertThat(p.getter().getParameterCount()).isZero();
            assertThat(p.getter().getReturnType()).isSameAs(int.class);
            assertThat(p.setter().getParameterCount()).isEqualTo(1);
            assertThat(p.setter().getParameterTypes()[0]).isSameAs(int.class);
        });
    }

    @DynamoDbImmutable(builder = ImmutableWithPrimitiveBoolean.Builder.class)
    private static final class ImmutableWithPrimitiveBoolean {
        public boolean isAttribute() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder attribute(boolean attribute) {
                throw new UnsupportedOperationException();
            }

            public ImmutableWithPrimitiveBoolean build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithPrimitiveBoolean() {
        ImmutableInfo<ImmutableWithPrimitiveBoolean> immutableInfo =
            ImmutableIntrospector.getImmutableInfo(ImmutableWithPrimitiveBoolean.class);

        assertThat(immutableInfo.immutableClass()).isSameAs(ImmutableWithPrimitiveBoolean.class);
        assertThat(immutableInfo.builderClass()).isSameAs(ImmutableWithPrimitiveBoolean.Builder.class);
        assertThat(immutableInfo.buildMethod().getReturnType()).isSameAs(ImmutableWithPrimitiveBoolean.class);
        assertThat(immutableInfo.buildMethod().getParameterCount()).isZero();
        assertThat(immutableInfo.staticBuilderMethod()).isNotPresent();
        assertThat(immutableInfo.propertyDescriptors()).hasOnlyOneElementSatisfying(p -> {
            assertThat(p.name()).isEqualTo("attribute");
            assertThat(p.getter().getParameterCount()).isZero();
            assertThat(p.getter().getReturnType()).isSameAs(boolean.class);
            assertThat(p.setter().getParameterCount()).isEqualTo(1);
            assertThat(p.setter().getParameterTypes()[0]).isSameAs(boolean.class);
        });
    }

    @DynamoDbImmutable(builder = ImmutableWithStaticBuilder.Builder.class)
    private static final class ImmutableWithStaticBuilder {
        public boolean isAttribute() {
            throw new UnsupportedOperationException();
        }

        public static Builder builder() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            private Builder() {
            }

            public Builder attribute(boolean attribute) {
                throw new UnsupportedOperationException();
            }

            public ImmutableWithStaticBuilder build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithStaticBuilder() {
        ImmutableInfo<ImmutableWithStaticBuilder> immutableInfo =
            ImmutableIntrospector.getImmutableInfo(ImmutableWithStaticBuilder.class);

        assertThat(immutableInfo.immutableClass()).isSameAs(ImmutableWithStaticBuilder.class);
        assertThat(immutableInfo.builderClass()).isSameAs(ImmutableWithStaticBuilder.Builder.class);
        assertThat(immutableInfo.buildMethod().getReturnType()).isSameAs(ImmutableWithStaticBuilder.class);
        assertThat(immutableInfo.buildMethod().getParameterCount()).isZero();
        assertThat(immutableInfo.staticBuilderMethod())
            .hasValueSatisfying(m -> assertThat(m.getName()).isEqualTo("builder"));
        assertThat(immutableInfo.propertyDescriptors()).hasOnlyOneElementSatisfying(p -> {
            assertThat(p.name()).isEqualTo("attribute");
            assertThat(p.getter().getParameterCount()).isZero();
            assertThat(p.getter().getReturnType()).isSameAs(boolean.class);
            assertThat(p.setter().getParameterCount()).isEqualTo(1);
            assertThat(p.setter().getParameterTypes()[0]).isSameAs(boolean.class);
        });
    }

    /**
     * Handwritten equivalent of Lombok {@code @Value}/{@code @Builder} for field {@code __encryption_keyId}
     * (issue #5589): getter {@code get__encryption_keyId()} and fluent builder {@code __encryption_keyId(...)}.
     */
    @DynamoDbImmutable(builder = ImmutableWithLeadingUnderscoreGetter.Builder.class)
    private static final class ImmutableWithLeadingUnderscoreGetter {
        public String getId() {
            throw new UnsupportedOperationException();
        }

        public String get__encryption_keyId() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder id(String id) {
                throw new UnsupportedOperationException();
            }

            public Builder __encryption_keyId(String encryptionKeyId) {
                throw new UnsupportedOperationException();
            }

            public ImmutableWithLeadingUnderscoreGetter build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithLeadingUnderscoreGetter_matchesFluentBuilder() {
        ImmutableInfo<ImmutableWithLeadingUnderscoreGetter> immutableInfo =
            ImmutableIntrospector.getImmutableInfo(ImmutableWithLeadingUnderscoreGetter.class);

        assertThat(immutableInfo.propertyDescriptors()).hasSize(2);
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("id");
            assertThat(p.getter().getName()).isEqualTo("getId");
            assertThat(p.setter().getName()).isEqualTo("id");
        });
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("__encryption_keyId");
            assertThat(p.getter().getName()).isEqualTo("get__encryption_keyId");
            assertThat(p.setter().getName()).isEqualTo("__encryption_keyId");
        });
    }

    /**
     * Handwritten method-name support for {@code $} (not Lombok-generated): {@code get$encryptionKey()} paired
     * with fluent builder {@code $encryptionKey(...)}.
     */
    @DynamoDbImmutable(builder = ImmutableWithDollarGetter.Builder.class)
    private static final class ImmutableWithDollarGetter {
        public String getId() {
            throw new UnsupportedOperationException();
        }

        public String get$encryptionKey() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder id(String id) {
                throw new UnsupportedOperationException();
            }

            public Builder $encryptionKey(String encryptionKey) {
                throw new UnsupportedOperationException();
            }

            public ImmutableWithDollarGetter build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithDollarGetter_matchesFluentBuilder() {
        ImmutableInfo<ImmutableWithDollarGetter> immutableInfo =
            ImmutableIntrospector.getImmutableInfo(ImmutableWithDollarGetter.class);

        assertThat(immutableInfo.propertyDescriptors()).hasSize(2);
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("id");
            assertThat(p.getter().getName()).isEqualTo("getId");
            assertThat(p.setter().getName()).isEqualTo("id");
        });
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("$encryptionKey");
            assertThat(p.getter().getName()).isEqualTo("get$encryptionKey");
            assertThat(p.setter().getName()).isEqualTo("$encryptionKey");
        });
    }

    /**
     * Legacy underscore pairing: builder method uses the getter's original name
     * {@code get__encryption_keyId(...)} so the property remains {@code get__encryption_keyId}.
     */
    @DynamoDbImmutable(builder = ImmutableWithLegacyUnderscoreBuilder.Builder.class)
    private static final class ImmutableWithLegacyUnderscoreBuilder {
        public String getId() {
            throw new UnsupportedOperationException();
        }

        public String get__encryption_keyId() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder id(String id) {
                throw new UnsupportedOperationException();
            }

            public Builder get__encryption_keyId(String encryptionKeyId) {
                throw new UnsupportedOperationException();
            }

            public ImmutableWithLegacyUnderscoreBuilder build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithLegacyUnderscoreBuilder_usesOriginalGetterNameAsProperty() {
        ImmutableInfo<ImmutableWithLegacyUnderscoreBuilder> immutableInfo =
            ImmutableIntrospector.getImmutableInfo(ImmutableWithLegacyUnderscoreBuilder.class);

        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("get__encryption_keyId");
            assertThat(p.getter().getName()).isEqualTo("get__encryption_keyId");
            assertThat(p.setter().getName()).isEqualTo("get__encryption_keyId");
        });
    }

    /**
     * Legacy handwritten {@code $} pairing: builder method {@code get$encryptionKey(...)} keeps property
     * {@code get$encryptionKey}.
     */
    @DynamoDbImmutable(builder = ImmutableWithLegacyDollarBuilder.Builder.class)
    private static final class ImmutableWithLegacyDollarBuilder {
        public String getId() {
            throw new UnsupportedOperationException();
        }

        public String get$encryptionKey() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder id(String id) {
                throw new UnsupportedOperationException();
            }

            public Builder get$encryptionKey(String encryptionKey) {
                throw new UnsupportedOperationException();
            }

            public ImmutableWithLegacyDollarBuilder build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithLegacyDollarBuilder_usesOriginalGetterNameAsProperty() {
        ImmutableInfo<ImmutableWithLegacyDollarBuilder> immutableInfo =
            ImmutableIntrospector.getImmutableInfo(ImmutableWithLegacyDollarBuilder.class);

        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("get$encryptionKey");
            assertThat(p.getter().getName()).isEqualTo("get$encryptionKey");
            assertThat(p.setter().getName()).isEqualTo("get$encryptionKey");
        });
    }

    /**
     * Both legacy {@code get__encryption_keyId(...)} and normalized {@code __encryption_keyId(...)} builders
     * exist for one getter. Raw getter name is preferred; the unused fluent builder remains unmatched and fails
     * validation.
     */
    @DynamoDbImmutable(builder = ImmutableWithAmbiguousUnderscoreBuilders.Builder.class)
    private static final class ImmutableWithAmbiguousUnderscoreBuilders {
        public String getId() {
            throw new UnsupportedOperationException();
        }

        public String get__encryption_keyId() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder id(String id) {
                throw new UnsupportedOperationException();
            }

            public Builder __encryption_keyId(String encryptionKeyId) {
                throw new UnsupportedOperationException();
            }

            public Builder get__encryption_keyId(String encryptionKeyId) {
                throw new UnsupportedOperationException();
            }

            public ImmutableWithAmbiguousUnderscoreBuilders build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithAmbiguousUnderscoreBuilders_prefersRawGetterNameAndRejectsLeftoverNormalized() {
        // Leftover must be the fluent builder __encryption_keyId(...), not get__encryption_keyId(...).
        // A plain "__encryption_keyId" substring check is too weak: it also matches get__encryption_keyId.
        assertThatThrownBy(() -> ImmutableIntrospector.getImmutableInfo(ImmutableWithAmbiguousUnderscoreBuilders.class))
            .isInstanceOf(IllegalArgumentException.class)
            .satisfies(ex -> assertThat(ex.getMessage())
                .contains("matching getter")
                // Method#toString uses DeclaringClass.__encryption_keyId(...); reject get__encryption_keyId leftover.
                .contains(".__encryption_keyId(")
                .doesNotContain("get__encryption_keyId"));
    }

    /**
     * Master-compatible colliding pairs in both getter declaration orders and across a few name shapes. Raw-name
     * preference must keep attributes {@code get_X}/{@code _X} (and {@code get$X}/{@code $X}) on any JVM
     * {@code Class#getMethods()} order; a single order can hide a normalized-first regression.
     */
    @DynamoDbImmutable(builder = ImmutableCollidingGetAThenUnderscoreA.Builder.class)
    private static final class ImmutableCollidingGetAThenUnderscoreA {
        public String getId() {
            throw new UnsupportedOperationException();
        }

        public String get_a() {
            throw new UnsupportedOperationException();
        }

        public String _a() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder id(String id) {
                throw new UnsupportedOperationException();
            }

            public Builder get_a(String value) {
                throw new UnsupportedOperationException();
            }

            public Builder _a(String value) {
                throw new UnsupportedOperationException();
            }

            public ImmutableCollidingGetAThenUnderscoreA build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @DynamoDbImmutable(builder = ImmutableCollidingUnderscoreAThenGetA.Builder.class)
    private static final class ImmutableCollidingUnderscoreAThenGetA {
        public String getId() {
            throw new UnsupportedOperationException();
        }

        public String _a() {
            throw new UnsupportedOperationException();
        }

        public String get_a() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder id(String id) {
                throw new UnsupportedOperationException();
            }

            public Builder _a(String value) {
                throw new UnsupportedOperationException();
            }

            public Builder get_a(String value) {
                throw new UnsupportedOperationException();
            }

            public ImmutableCollidingUnderscoreAThenGetA build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @DynamoDbImmutable(builder = ImmutableCollidingGetBThenUnderscoreB.Builder.class)
    private static final class ImmutableCollidingGetBThenUnderscoreB {
        public String getId() {
            throw new UnsupportedOperationException();
        }

        public String get_b() {
            throw new UnsupportedOperationException();
        }

        public String _b() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder id(String id) {
                throw new UnsupportedOperationException();
            }

            public Builder get_b(String value) {
                throw new UnsupportedOperationException();
            }

            public Builder _b(String value) {
                throw new UnsupportedOperationException();
            }

            public ImmutableCollidingGetBThenUnderscoreB build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @DynamoDbImmutable(builder = ImmutableCollidingUnderscoreBThenGetB.Builder.class)
    private static final class ImmutableCollidingUnderscoreBThenGetB {
        public String getId() {
            throw new UnsupportedOperationException();
        }

        public String _b() {
            throw new UnsupportedOperationException();
        }

        public String get_b() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder id(String id) {
                throw new UnsupportedOperationException();
            }

            public Builder _b(String value) {
                throw new UnsupportedOperationException();
            }

            public Builder get_b(String value) {
                throw new UnsupportedOperationException();
            }

            public ImmutableCollidingUnderscoreBThenGetB build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @DynamoDbImmutable(builder = ImmutableCollidingGetDollarXThenDollarX.Builder.class)
    private static final class ImmutableCollidingGetDollarXThenDollarX {
        public String getId() {
            throw new UnsupportedOperationException();
        }

        public String get$x() {
            throw new UnsupportedOperationException();
        }

        public String $x() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder id(String id) {
                throw new UnsupportedOperationException();
            }

            public Builder get$x(String value) {
                throw new UnsupportedOperationException();
            }

            public Builder $x(String value) {
                throw new UnsupportedOperationException();
            }

            public ImmutableCollidingGetDollarXThenDollarX build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @DynamoDbImmutable(builder = ImmutableCollidingDollarXThenGetDollarX.Builder.class)
    private static final class ImmutableCollidingDollarXThenGetDollarX {
        public String getId() {
            throw new UnsupportedOperationException();
        }

        public String $x() {
            throw new UnsupportedOperationException();
        }

        public String get$x() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder id(String id) {
                throw new UnsupportedOperationException();
            }

            public Builder $x(String value) {
                throw new UnsupportedOperationException();
            }

            public Builder get$x(String value) {
                throw new UnsupportedOperationException();
            }

            public ImmutableCollidingDollarXThenGetDollarX build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithCollidingUnderscoreGetters_keepsMasterCompatibleAttributeNames() {
        assertCollidingPairKeepsMasterCompatibleNames(ImmutableCollidingGetAThenUnderscoreA.class, "get_a", "_a");
        assertCollidingPairKeepsMasterCompatibleNames(ImmutableCollidingUnderscoreAThenGetA.class, "get_a", "_a");
        assertCollidingPairKeepsMasterCompatibleNames(ImmutableCollidingGetBThenUnderscoreB.class, "get_b", "_b");
        assertCollidingPairKeepsMasterCompatibleNames(ImmutableCollidingUnderscoreBThenGetB.class, "get_b", "_b");
        assertCollidingPairKeepsMasterCompatibleNames(ImmutableCollidingGetDollarXThenDollarX.class, "get$x", "$x");
        assertCollidingPairKeepsMasterCompatibleNames(ImmutableCollidingDollarXThenGetDollarX.class, "get$x", "$x");
    }

    private static void assertCollidingPairKeepsMasterCompatibleNames(Class<?> immutableClass,
                                                                      String getPrefixedName,
                                                                      String bareName) {
        ImmutableInfo<?> immutableInfo = ImmutableIntrospector.getImmutableInfo(immutableClass);

        assertThat(immutableInfo.propertyDescriptors()).hasSize(3);
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("id");
            assertThat(p.getter().getName()).isEqualTo("getId");
            assertThat(p.setter().getName()).isEqualTo("id");
        });
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo(getPrefixedName);
            assertThat(p.getter().getName()).isEqualTo(getPrefixedName);
            assertThat(p.setter().getName()).isEqualTo(getPrefixedName);
        });
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo(bareName);
            assertThat(p.getter().getName()).isEqualTo(bareName);
            assertThat(p.setter().getName()).isEqualTo(bareName);
        });
    }

    /**
     * Out of scope for #5589: {@code is_} boolean getters are not stripped to fluent {@code _flag} builder names.
     */
    @DynamoDbImmutable(builder = ImmutableWithIsUnderscoreFlag.Builder.class)
    private static final class ImmutableWithIsUnderscoreFlag {
        public String getId() {
            throw new UnsupportedOperationException();
        }

        public boolean is_flag() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder id(String id) {
                throw new UnsupportedOperationException();
            }

            public Builder _flag(boolean flag) {
                throw new UnsupportedOperationException();
            }

            public ImmutableWithIsUnderscoreFlag build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithIsUnderscoreFlag_doesNotMatchFluentBuilder_outOfScope() {
        exception.expect(IllegalArgumentException.class);
        exception.expectMessage("is_flag");
        exception.expectMessage("matching setter");
        ImmutableIntrospector.getImmutableInfo(ImmutableWithIsUnderscoreFlag.class);
    }

    /**
     * Out of scope for #5589: {@code set_} builders are not normalized to match {@code get_a()} → {@code _a}.
     */
    @DynamoDbImmutable(builder = ImmutableWithGetAAndSetA.Builder.class)
    private static final class ImmutableWithGetAAndSetA {
        public String getId() {
            throw new UnsupportedOperationException();
        }

        public String get_a() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder id(String id) {
                throw new UnsupportedOperationException();
            }

            public Builder set_a(String value) {
                throw new UnsupportedOperationException();
            }

            public ImmutableWithGetAAndSetA build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithGetAAndSetA_doesNotMatchSetPrefixedBuilder_outOfScope() {
        exception.expect(IllegalArgumentException.class);
        exception.expectMessage("get_a");
        exception.expectMessage("matching setter");
        ImmutableIntrospector.getImmutableInfo(ImmutableWithGetAAndSetA.class);
    }

    @DynamoDbImmutable(builder = ImmutableWithUrlAndLowercaseGetter.Builder.class)
    private static final class ImmutableWithUrlAndLowercaseGetter {
        public String getId() {
            throw new UnsupportedOperationException();
        }

        public String getURL() {
            throw new UnsupportedOperationException();
        }

        public String getfoo() {
            throw new UnsupportedOperationException();
        }

        public static final class Builder {
            public Builder id(String id) {
                throw new UnsupportedOperationException();
            }

            public Builder uRL(String url) {
                throw new UnsupportedOperationException();
            }

            public Builder getfoo(String foo) {
                throw new UnsupportedOperationException();
            }

            public ImmutableWithUrlAndLowercaseGetter build() {
                throw new UnsupportedOperationException();
            }
        }
    }

    @Test
    public void immutableWithUrlAndLowercaseGetter_preservesExistingNormalization() {
        ImmutableInfo<ImmutableWithUrlAndLowercaseGetter> immutableInfo =
            ImmutableIntrospector.getImmutableInfo(ImmutableWithUrlAndLowercaseGetter.class);

        assertThat(immutableInfo.propertyDescriptors()).hasSize(3);
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("id");
            assertThat(p.getter().getName()).isEqualTo("getId");
            assertThat(p.setter().getName()).isEqualTo("id");
        });
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("uRL");
            assertThat(p.getter().getName()).isEqualTo("getURL");
            assertThat(p.setter().getName()).isEqualTo("uRL");
        });
        assertThat(immutableInfo.propertyDescriptors()).anySatisfy(p -> {
            assertThat(p.name()).isEqualTo("getfoo");
            assertThat(p.getter().getName()).isEqualTo("getfoo");
            assertThat(p.setter().getName()).isEqualTo("getfoo");
        });
    }
}
