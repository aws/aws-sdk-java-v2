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

package software.amazon.awssdk.http;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class HttpExecuteRequestTest {

    private static final TestExecutionAttribute<String> FIRST_ATTRIBUTE =
        new TestExecutionAttribute<>(String.class);
    private static final TestExecutionAttribute<String> SECOND_ATTRIBUTE =
        new TestExecutionAttribute<>(String.class);

    @Test
    void build_whenAttributesAreNotConfigured_returnsEmptyAttributes() {
        HttpExecuteRequest request = HttpExecuteRequest.builder().build();

        assertThat(request.httpExecutionAttributes()).isNotNull();
        assertThat(request.httpExecutionAttributes().getAttribute(FIRST_ATTRIBUTE)).isNull();
    }

    @Test
    void putHttpExecutionAttribute_whenRequestIsBuilt_preservesAttribute() {
        HttpExecuteRequest request = HttpExecuteRequest.builder()
                                                       .putHttpExecutionAttribute(FIRST_ATTRIBUTE, "first")
                                                       .build();

        assertThat(request.httpExecutionAttributes().getAttribute(FIRST_ATTRIBUTE)).isEqualTo("first");
    }

    @Test
    void httpExecutionAttributes_whenAttributesWereAdded_replacesAddedAttributes() {
        SdkHttpExecutionAttributes attributes = SdkHttpExecutionAttributes.builder()
                                                                          .put(SECOND_ATTRIBUTE, "second")
                                                                          .build();

        HttpExecuteRequest request = HttpExecuteRequest.builder()
                                                       .putHttpExecutionAttribute(FIRST_ATTRIBUTE, "first")
                                                       .httpExecutionAttributes(attributes)
                                                       .build();

        assertThat(request.httpExecutionAttributes().getAttribute(FIRST_ATTRIBUTE)).isNull();
        assertThat(request.httpExecutionAttributes().getAttribute(SECOND_ATTRIBUTE)).isEqualTo("second");
    }

    private static final class TestExecutionAttribute<T> extends SdkHttpExecutionAttribute<T> {

        private TestExecutionAttribute(Class<T> valueType) {
            super(valueType);
        }
    }
}
