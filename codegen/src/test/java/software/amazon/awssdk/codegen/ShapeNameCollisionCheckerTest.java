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

package software.amazon.awssdk.codegen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.assertj.core.api.AbstractThrowableAssert;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.codegen.model.config.customization.CustomizationConfig;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.model.intermediate.OperationModel;
import software.amazon.awssdk.codegen.model.intermediate.ShapeModel;
import software.amazon.awssdk.codegen.model.intermediate.ShapeType;
import software.amazon.awssdk.codegen.model.service.ServiceModel;
import software.amazon.awssdk.codegen.utils.ModelLoaderUtils;
import software.amazon.awssdk.codegen.validation.ModelInvalidException;
import software.amazon.awssdk.codegen.validation.ValidationEntry;
import software.amazon.awssdk.codegen.validation.ValidationErrorId;

public class ShapeNameCollisionCheckerTest {

    @Test
    public void build_exceptionsMapToSameName_throws() {
        assertFailsWith(() -> build("exceptions", noAllowedCollisions()), ValidationErrorId.SHAPE_NAME_COLLISION)
            .hasMessageContaining("exception shape 'LimitExceededException'")
            .hasMessageContaining("exception shape 'LimitExceededFault'")
            .hasMessageContaining("Java class name 'LimitExceededException'")
            .hasMessageContaining("renameShapes")
            .hasMessageContaining("map 'LimitExceededException' to the name of the exception shape to generate (for example "
                                  + "'LimitExceededException') in the allowedShapeNameCollisions customization")
            .hasMessageContaining("can change the error code");
    }

    @Test
    public void build_exceptionsMapToSameNameAndLaterShapeIsKept_keepsLaterShape() {
        IntermediateModel model = build("exceptions", allowedCollisions("LimitExceededException", "LimitExceededException"));

        ShapeModel exception = model.getShapes().get("LimitExceededException");
        assertThat(exception.getC2jName()).isEqualTo("LimitExceededException");
        assertThat(exception.getErrorCode()).isEqualTo("LimitExceededException");
    }

    @Test
    public void build_exceptionsMapToSameNameAndEarlierShapeIsKept_keepsEarlierShape() {
        IntermediateModel model = build("exceptions", allowedCollisions("LimitExceededException", "LimitExceededFault"));

        ShapeModel exception = model.getShapes().get("LimitExceededException");
        assertThat(exception.getC2jName()).isEqualTo("LimitExceededFault");
        assertThat(exception.getErrorCode()).isEqualTo("LimitExceeded");
    }

    @Test
    public void build_threeExceptionsMapToSameNameAndMiddleShapeIsKept_keepsMiddleShape() {
        IntermediateModel model = build("three-exceptions", allowedCollisions("LimitExceededException", "LimitExceededFault"));

        assertThat(model.getShapes().get("LimitExceededException").getC2jName()).isEqualTo("LimitExceededFault");
    }

    @Test
    public void build_exceptionsMapToSameNameAndKeptShapeDoesNotCollide_throws() {
        assertFailsWith(() -> build("exceptions", allowedCollisions("LimitExceededException", "SomeOtherShape")),
                        ValidationErrorId.INVALID_CODEGEN_CUSTOMIZATION)
            .hasMessageContaining("keeps shape 'SomeOtherShape' for the Java class name 'LimitExceededException'");
    }

    @Test
    public void build_exceptionsMapToSameNameAndOtherNameIsAllowed_throws() {
        assertFailsWith(() -> build("exceptions", allowedCollisions("SomeOtherException", "SomeOther")),
                        ValidationErrorId.SHAPE_NAME_COLLISION)
            .hasMessageContaining("LimitExceededException");
    }

    @Test
    public void build_modelShapeMapsToExceptionName_throws() {
        assertFailsWith(() -> build("model-and-exception", noAllowedCollisions()), ValidationErrorId.SHAPE_NAME_COLLISION)
            .hasMessageContaining("exception shape 'ThrottledFault'")
            .hasMessageContaining("the shape 'ThrottledException'")
            .hasMessageContaining("renameShapes")
            .hasMessageContaining("Only collisions between two exception shapes can be allowed")
            .satisfies(e -> assertThat(e.getMessage()).doesNotContain("the name of the exception shape to generate"));
    }

    @Test
    public void build_modelShapeMapsToExceptionNameAndNameIsAllowed_throws() {
        assertFailsWith(() -> build("model-and-exception", allowedCollisions("ThrottledException", "ThrottledFault")),
                        ValidationErrorId.SHAPE_NAME_COLLISION)
            .hasMessageContaining("Only collisions between two exception shapes can be allowed");
    }

    @Test
    public void build_modelShapeMapsToRequestName_throws() {
        assertFailsWith(() -> build("model-and-request", noAllowedCollisions()), ValidationErrorId.SHAPE_NAME_COLLISION)
            .hasMessageContaining("request shape 'PingInput' of operation 'Ping'")
            .hasMessageContaining("the shape 'PingRequest'")
            .hasMessageContaining("The shape 'PingRequest' is used by a member of another shape, so it cannot be dropped.")
            .hasMessageContaining("Only collisions between two exception shapes can be allowed");
    }

    @Test
    public void build_unusedModelShapesMapToRequestAndResponseNames_keepsOperationShapes() {
        IntermediateModel model = build("unused-model-and-request", noAllowedCollisions());

        ShapeModel request = model.getShapes().get("PingRequest");
        assertThat(request.getC2jName()).isEqualTo("PingInput");
        assertThat(request.getShapeType()).isEqualTo(ShapeType.Request);
        ShapeModel response = model.getShapes().get("PingResponse");
        assertThat(response.getC2jName()).isEqualTo("PingOutput");
        assertThat(response.getShapeType()).isEqualTo(ShapeType.Response);
    }

    @Test
    public void build_modelShapeUsedOnlyByUnreachableShapeMapsToRequestName_keepsRequestShape() {
        IntermediateModel model = build("unreachable-member-and-request", noAllowedCollisions());

        ShapeModel request = model.getShapes().get("PingRequest");
        assertThat(request.getC2jName()).isEqualTo("PingInput");
        assertThat(request.getShapeType()).isEqualTo(ShapeType.Request);
        assertThat(model.getShapes()).doesNotContainKey("UnusedWrapper");
    }

    @Test
    public void build_unusedModelShapesMapToEmptyRequestAndResponseNames_keepsEmptyShapes() {
        IntermediateModel model = build("unused-model-and-empty-shapes", noAllowedCollisions());

        ShapeModel request = model.getShapes().get("PingRequest");
        assertThat(request.getShapeType()).isEqualTo(ShapeType.Request);
        assertThat(request.getMembers()).isEmpty();
        ShapeModel response = model.getShapes().get("PingResponse");
        assertThat(response.getShapeType()).isEqualTo(ShapeType.Response);
        assertThat(response.getMembers()).isEmpty();
    }

    @Test
    public void build_modelShapeMapsToRequestNameAndNameIsAllowed_throws() {
        assertFailsWith(() -> build("model-and-request", allowedCollisions("PingRequest", "PingRequest")),
                        ValidationErrorId.SHAPE_NAME_COLLISION)
            .hasMessageContaining("Only collisions between two exception shapes can be allowed");
    }

    @Test
    public void build_requestAndResponseShapesAlsoUsedAsModelShapes_succeeds() {
        IntermediateModel model = build("shared-request", noAllowedCollisions());

        assertThat(model.getShapes().get("PingRequest").getShapeType()).isEqualTo(ShapeType.Request);
        assertThat(model.getShapes().get("PingResponse").getShapeType()).isEqualTo(ShapeType.Response);
    }

    @Test
    public void build_operationsMapToSameRequestName_throws() {
        assertFailsWith(() -> build("operation-requests", noAllowedCollisions()), ValidationErrorId.SHAPE_NAME_COLLISION)
            .hasMessageContaining("of operation 'GetFoo'")
            .hasMessageContaining("of operation 'GetFOO'")
            .hasMessageContaining("Java class name 'GetFooRequest'")
            .hasMessageContaining("the service model must give them distinct names")
            .hasMessageContaining("Only collisions between two exception shapes can be allowed")
            .satisfies(e -> assertThat(e.getMessage()).doesNotContain("renameShapes"));
    }

    @Test
    public void build_operationsMapToSameResponseName_throws() {
        assertFailsWith(() -> build("operation-responses", noAllowedCollisions()), ValidationErrorId.SHAPE_NAME_COLLISION)
            .hasMessageContaining("response shape 'GetFooOutputA' of operation 'GetFoo'")
            .hasMessageContaining("response shape 'GetFooOutputB' of operation 'GetFOO'")
            .hasMessageContaining("Java class name 'GetFooResponse'")
            .hasMessageContaining("the service model must give them distinct names");
    }

    @Test
    public void build_operationsMapToSameEmptyRequestName_throws() {
        assertFailsWith(() -> build("empty-operation-requests", noAllowedCollisions()),
                        ValidationErrorId.SHAPE_NAME_COLLISION)
            .hasMessageContaining("empty request shape generated for operation 'GetFoo'")
            .hasMessageContaining("empty request shape generated for operation 'GetFOO'")
            .hasMessageContaining("Java class name 'GetFooRequest'");
    }

    @Test
    public void build_modelShapeMapsToEmptyRequestName_throws() {
        assertFailsWith(() -> build("empty-input", noAllowedCollisions()), ValidationErrorId.SHAPE_NAME_COLLISION)
            .hasMessageContaining("The shape 'PingRequest'")
            .hasMessageContaining("empty request shape generated for operation 'Ping'")
            .hasMessageContaining("is used by a member of another shape");
    }

    @Test
    public void build_modelShapeMapsToEmptyRequestNameAndNameIsAllowed_throws() {
        assertFailsWith(() -> build("empty-input", allowedCollisions("PingRequest", "PingRequest")),
                        ValidationErrorId.SHAPE_NAME_COLLISION)
            .hasMessageContaining("Only collisions between two exception shapes can be allowed");
    }

    @Test
    public void build_modelShapeMapsToEmptyResponseName_throws() {
        assertFailsWith(() -> build("empty-output", noAllowedCollisions()), ValidationErrorId.SHAPE_NAME_COLLISION)
            .hasMessageContaining("The shape 'PingResponse'")
            .hasMessageContaining("empty response shape generated for operation 'Ping'");
    }

    @Test
    public void build_allowedCollisionThatDoesNotCollide_throws() {
        CustomizationConfig config = allowedCollisions("PingRequest", "PingRequest", "UnusedException", "Unused");
        assertFailsWith(() -> build("shared-request", config),
                        ValidationErrorId.INVALID_CODEGEN_CUSTOMIZATION)
            .hasMessageContaining("[PingRequest, UnusedException]");
    }

    @Test
    public void build_nullAllowedCollisions_treatedAsEmpty() {
        CustomizationConfig config = CustomizationConfig.create();
        config.setAllowedShapeNameCollisions(null);

        assertThat(build("shared-request", config).getShapes()).containsKey("PingRequest");
        assertFailsWith(() -> build("exceptions", config), ValidationErrorId.SHAPE_NAME_COLLISION);
    }

    @Test
    public void addEmptyOutputShape_processOutsideBuild_addsEmptyResponse() {
        IntermediateModelBuilder builder = new IntermediateModelBuilder(c2jModels("empty-output", noAllowedCollisions()));
        Map<String, OperationModel> operations = Collections.singletonMap("Ping", new OperationModel());

        Map<String, ShapeModel> shapes = new AddEmptyOutputShape(builder).process(operations, Collections.emptyMap());

        assertThat(shapes).containsOnlyKeys("PingResponse");
    }

    private static AbstractThrowableAssert<?, ? extends Throwable> assertFailsWith(Runnable build,
                                                                                ValidationErrorId errorId) {
        return assertThatThrownBy(build::run)
            .isInstanceOf(ModelInvalidException.class)
            .satisfies(e -> assertThat(((ModelInvalidException) e).validationEntries())
                .extracting(ValidationEntry::getErrorId)
                .containsExactly(errorId));
    }

    private static CustomizationConfig noAllowedCollisions() {
        return allowedCollisions();
    }

    /**
     * @param javaClassNamesAndKeptShapes alternating Java class names and the name of the exception shape to keep for each
     */
    private static CustomizationConfig allowedCollisions(String... javaClassNamesAndKeptShapes) {
        Map<String, String> allowed = new HashMap<>();
        for (int i = 0; i < javaClassNamesAndKeptShapes.length; i += 2) {
            allowed.put(javaClassNamesAndKeptShapes[i], javaClassNamesAndKeptShapes[i + 1]);
        }
        CustomizationConfig config = CustomizationConfig.create();
        config.setAllowedShapeNameCollisions(allowed);
        return config;
    }

    private static IntermediateModel build(String modelDir, CustomizationConfig config) {
        return new IntermediateModelBuilder(c2jModels(modelDir, config)).build();
    }

    private static C2jModels c2jModels(String modelDir, CustomizationConfig config) {
        File modelFile = new File(ShapeNameCollisionCheckerTest.class
                                      .getResource("poet/client/c2j/shape-name-collision/" + modelDir + "/service-2.json")
                                      .getFile());
        return C2jModels.builder()
                        .serviceModel(ModelLoaderUtils.loadModel(ServiceModel.class, modelFile))
                        .customizationConfig(config)
                        .build();
    }
}
