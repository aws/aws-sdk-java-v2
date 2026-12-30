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

package software.amazon.awssdk.codegen.customization.processors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.codegen.model.service.ServiceModel;
import software.amazon.awssdk.codegen.model.service.Shape;

public class RenameShapesProcessorTest {

    @Test
    public void preprocess_renamesShape() {
        ServiceModel serviceModel = serviceModel("A", "B");
        Map<String, String> renames = new HashMap<>();
        renames.put("A", "X");

        new RenameShapesProcessor(renames).preprocess(serviceModel);

        assertThat(serviceModel.getShapes()).containsOnlyKeys("X", "B");
    }

    @Test
    public void preprocess_twoShapesRenamedToSameName_throws() {
        ServiceModel serviceModel = serviceModel("A", "B");
        Map<String, String> renames = new LinkedHashMap<>();
        renames.put("A", "X");
        renames.put("B", "X");

        assertThatIllegalStateException()
            .isThrownBy(() -> new RenameShapesProcessor(renames).preprocess(serviceModel))
            .withMessageContaining("[A] and [B] are both renamed to [X]");
        assertThat(serviceModel.getShapes()).containsOnlyKeys("A", "B");
    }

    private static ServiceModel serviceModel(String... shapeNames) {
        Map<String, Shape> shapes = new LinkedHashMap<>();
        for (String shapeName : shapeNames) {
            Shape shape = new Shape();
            shape.setType("structure");
            shape.setMembers(new HashMap<>());
            shapes.put(shapeName, shape);
        }
        ServiceModel serviceModel = new ServiceModel();
        serviceModel.setShapes(shapes);
        serviceModel.setOperations(new HashMap<>());
        return serviceModel;
    }
}
