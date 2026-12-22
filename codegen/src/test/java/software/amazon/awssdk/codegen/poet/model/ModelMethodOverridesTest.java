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

package software.amazon.awssdk.codegen.poet.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.squareup.javapoet.ClassName;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.codegen.model.intermediate.ListModel;
import software.amazon.awssdk.codegen.model.intermediate.MemberModel;
import software.amazon.awssdk.codegen.model.intermediate.ParameterHttpMapping;
import software.amazon.awssdk.codegen.model.intermediate.ShapeModel;

class ModelMethodOverridesTest {
    private static final int QUICKSIGHT_CAPABILITIES_MEMBER_COUNT = 659;

    private final ModelMethodOverrides modelMethodOverrides =
        new ModelMethodOverrides(ClassName.get("software.amazon.awssdk.test", "LargeShape"), null);

    @ParameterizedTest
    @ValueSource(ints = {1, QUICKSIGHT_CAPABILITIES_MEMBER_COUNT})
    void equalsBySdkFieldsMethod_withSmallAndLargeModels_generatesFlatStatements(int memberCount) {
        String method = modelMethodOverrides.equalsBySdkFieldsMethod(shapeWithMembers(memberCount)).toString();

        assertThat(method).contains("if (hasMember0() != other.hasMember0()) {")
                          .contains("return true;")
                          .doesNotContain("&&");
        assertThat(countOccurrences(method, "Objects.equals")).isEqualTo(memberCount);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, QUICKSIGHT_CAPABILITIES_MEMBER_COUNT})
    void toStringMethod_withSmallAndLargeModels_generatesFlatStatements(int memberCount) {
        String method = modelMethodOverrides.toStringMethod(shapeWithMembers(memberCount)).toString();

        assertThat(method).contains("ToString toStringBuilder =")
                          .contains("toStringBuilder.add(\"Member0\", hasMember0() ? member0() : null);")
                          .contains("return toStringBuilder.build();");
        assertThat(countOccurrences(method, "toStringBuilder.add(")).isEqualTo(memberCount);
    }

    @Test
    void toStringMethod_whenShapeIsSensitive_returnsRedactedPlaceholder() {
        ShapeModel shape = shapeWithMembers(2);
        shape.setSensitive(true);

        String method = modelMethodOverrides.toStringMethod(shape).toString();

        assertThat(method).contains("return \"LargeShape(*** Sensitive Data Redacted ***)\";")
                          .doesNotContain("toStringBuilder")
                          .doesNotContain("member0()")
                          .doesNotContain("member1()");
    }

    private static ShapeModel shapeWithMembers(int memberCount) {
        ShapeModel shape = new ShapeModel("LargeShape");
        shape.setShapeName("LargeShape");

        List<MemberModel> members = new ArrayList<>();
        for (int i = 0; i < memberCount; i++) {
            MemberModel member = new MemberModel();
            member.setName("Member" + i);
            member.setFluentGetterMethodName("member" + i);
            member.setHttp(new ParameterHttpMapping());
            if (i == 0) {
                member.setListModel(new ListModel());
                member.setExistenceCheckMethodName("hasMember0");
            }
            members.add(member);
        }
        shape.setMembers(members);
        return shape;
    }

    private static int countOccurrences(String value, String token) {
        int count = 0;
        int index = value.indexOf(token);
        while (index >= 0) {
            count++;
            index = value.indexOf(token, index + token.length());
        }
        return count;
    }
}
