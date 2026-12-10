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

package software.amazon.awssdk.codegen.emitters.tasks;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.codegen.emitters.GeneratorTaskParams;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.poet.ClientTestModels;

class EndpointProviderTasksTest {

    @Test
    void createTasks_whenModelHasWaiters_leavesJmesPathRuntimeToWaitersTasks() throws Exception {
        IntermediateModel model = ClientTestModels.queryServiceModels();
        assertThat(model.hasWaiters()).isTrue();
        GeneratorTaskParams params = GeneratorTaskParams.create(model, "sources/", "tests/", "resources/");

        assertThat(new EndpointProviderTasks(params).createTasks())
            .noneMatch(JmesPathRuntimeGeneratorTask.class::isInstance);
        assertThat(new WaitersGeneratorTasks(params).createTasks())
            .filteredOn(JmesPathRuntimeGeneratorTask.class::isInstance)
            .hasSize(1);
    }

    @Test
    void createTasks_whenModelHasOperationContextParamsAndNoWaiters_generatesJmesPathRuntime() throws Exception {
        IntermediateModel model = ClientTestModels.stringArrayServiceModels();
        assertThat(model.hasWaiters()).isFalse();
        GeneratorTaskParams params = GeneratorTaskParams.create(model, "sources/", "tests/", "resources/");

        assertThat(new EndpointProviderTasks(params).createTasks())
            .filteredOn(JmesPathRuntimeGeneratorTask.class::isInstance)
            .hasSize(1);
    }
}
