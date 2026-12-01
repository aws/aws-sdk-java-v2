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

package software.amazon.awssdk.services.s3.presigner.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;

import java.time.Duration;
import nl.jqno.equalsverifier.EqualsVerifier;
import nl.jqno.equalsverifier.Warning;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.model.GetPartRequest;

class GetPartPresignRequestTest {
    private static final GetPartRequest GET_PART_REQUEST = GetPartRequest.builder()
                                                                         .bucket("some-bucket")
                                                                         .key("some-key")
                                                                         .uploadId("some-upload-id")
                                                                         .partNumber(1)
                                                                         .build();

    @Test
    void equalsAndHashCode_shouldFollowContract() {
        EqualsVerifier.forClass(GetPartPresignRequest.class)
                      .withPrefabValues(GetPartRequest.class,
                                        GetPartRequest.builder().bucket("b1").key("k1").uploadId("u1").partNumber(1).build(),
                                        GetPartRequest.builder().bucket("b2").key("k2").uploadId("u2").partNumber(2).build())
                      .suppress(Warning.NULL_FIELDS, Warning.STRICT_INHERITANCE)
                      .verify();
    }

    @Test
    void build_withAllProperties_setsFields() {
        GetPartPresignRequest request = GetPartPresignRequest.builder()
                                                             .getPartRequest(GET_PART_REQUEST)
                                                             .signatureDuration(Duration.ofSeconds(123L))
                                                             .build();

        assertThat(request.getPartRequest()).isEqualTo(GET_PART_REQUEST);
        assertThat(request.signatureDuration()).isEqualTo(Duration.ofSeconds(123L));
    }

    @Test
    void build_withoutGetPartRequest_throwsNullPointerException() {
        assertThatThrownBy(() -> GetPartPresignRequest.builder()
                                                      .signatureDuration(Duration.ofSeconds(123L))
                                                      .build())
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("getPartRequest");
    }

    @Test
    void build_withoutSignatureDuration_throwsNullPointerException() {
        assertThatThrownBy(() -> GetPartPresignRequest.builder()
                                                      .getPartRequest(GET_PART_REQUEST)
                                                      .build())
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("signatureDuration");
    }

    @Test
    void toBuilder_preservesProperties() {
        GetPartPresignRequest request = GetPartPresignRequest.builder()
                                                             .getPartRequest(GET_PART_REQUEST)
                                                             .signatureDuration(Duration.ofSeconds(123L))
                                                             .build();

        GetPartPresignRequest copy = request.toBuilder().build();

        assertThat(copy.getPartRequest()).isEqualTo(GET_PART_REQUEST);
        assertThat(copy.signatureDuration()).isEqualTo(Duration.ofSeconds(123L));
    }
}
