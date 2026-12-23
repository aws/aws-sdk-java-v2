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

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.codegen.model.config.customization.CustomizationConfig;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.model.intermediate.ShapeModel;
import software.amazon.awssdk.codegen.smithy.SmithyIntermediateModelBuilder;
import software.amazon.awssdk.codegen.smithy.SmithyModels;
import software.amazon.smithy.model.Model;

class RemoveUnusedShapesTest {
    private static final String MODEL =
        "$version: \"2.0\"\nnamespace demo\n\n"
        + "use aws.api#service\n"
        + "use aws.auth#sigv4\n"
        + "use aws.protocols#restJson1\n"
        + "@service(sdkId: \"Demo\")\n"
        + "@sigv4(name: \"demo\")\n"
        + "@restJson1\n"
        + "service DemoService { version: \"2024-01-01\", operations: [Subscribe] }\n"
        + "@http(method: \"POST\", uri: \"/subscribe\")\n"
        + "operation Subscribe { input: SubscribeRequest, output: SubscribeResponse }\n"
        + "structure SubscribeRequest {}\n"
        + "structure SubscribeResponse { @httpPayload events: EventStream }\n"
        + "@streaming union EventStream { message: MessageEvent, error: ErrorEvent }\n"
        + "structure MessageEvent { value: String }\n"
        + "@error(\"client\") structure ErrorEvent { message: String }\n";

    @Test
    void removeUnusedShapes_whenOnlyEventStreamReferencesErrorWithoutExceptionSuffix_keepsException() {
        IntermediateModel model = build(MODEL);

        ShapeModel eventStream = model.getShapes().get("EventStream");
        assertThat(model.getShapes()).containsKey("ErrorEventException");
        assertThat(eventStream.getMemberByC2jName("error").getShape())
            .isSameAs(model.getShapes().get("ErrorEventException"));
    }

    private static IntermediateModel build(String smithy) {
        Model model = Model.assembler()
                           .discoverModels(Model.class.getClassLoader())
                           .addUnparsedModel("test.smithy", smithy)
                           .assemble()
                           .unwrap();
        return new SmithyIntermediateModelBuilder(SmithyModels.builder()
                                                              .model(model)
                                                              .customizationConfig(CustomizationConfig.create())
                                                              .build())
            .build();
    }
}
