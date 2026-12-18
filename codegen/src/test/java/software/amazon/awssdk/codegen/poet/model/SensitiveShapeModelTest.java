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

import static org.hamcrest.MatcherAssert.assertThat;
import static software.amazon.awssdk.codegen.poet.PoetMatchers.generatesTo;

import java.io.File;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.codegen.C2jModels;
import software.amazon.awssdk.codegen.IntermediateModelBuilder;
import software.amazon.awssdk.codegen.model.config.customization.CustomizationConfig;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.model.service.ServiceModel;
import software.amazon.awssdk.codegen.utils.ModelLoaderUtils;

class SensitiveShapeModelTest {
    private static IntermediateModel intermediateModel;

    @BeforeAll
    static void setUp() {
        File serviceModelFile = new File(SensitiveShapeModelTest.class.getResource("sensitive/service-2.json").getFile());
        File configFile = new File(SensitiveShapeModelTest.class.getResource("sensitive/customization.config").getFile());

        intermediateModel = new IntermediateModelBuilder(
            C2jModels.builder()
                     .serviceModel(ModelLoaderUtils.loadModel(ServiceModel.class, serviceModelFile))
                     .customizationConfig(ModelLoaderUtils.loadModel(CustomizationConfig.class, configFile))
                     .build())
            .build();
    }

    @Test
    void generate_whenStructureIsSensitive_redactsWholeObjectInToString() {
        AwsServiceModel model = new AwsServiceModel(intermediateModel, intermediateModel.getShapes().get("SensitiveStructure"));

        assertThat(model, generatesTo("./sensitive/sensitivestructure.java"));
    }
}
