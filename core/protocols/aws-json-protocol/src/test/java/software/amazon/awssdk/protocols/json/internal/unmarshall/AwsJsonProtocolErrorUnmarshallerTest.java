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

package software.amazon.awssdk.protocols.json.internal.unmarshall;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Collections;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;
import software.amazon.awssdk.core.internal.InternalCoreExecutionAttribute;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.SdkHttpFullResponse;
import software.amazon.awssdk.thirdparty.jackson.core.JsonFactory;

class AwsJsonProtocolErrorUnmarshallerTest {
    private static final Duration RESPONSE_CLOCK_SKEW = Duration.ofMinutes(5);
    private static final Duration OPERATION_CLOCK_SKEW = Duration.ofMinutes(10);

    private final AwsJsonProtocolErrorUnmarshaller unmarshaller =
        AwsJsonProtocolErrorUnmarshaller.builder()
                                        .exceptionMetadataSupplier(ignored -> Optional.empty())
                                        .jsonProtocolUnmarshaller(JsonProtocolUnmarshaller.builder()
                                                                                          .defaultTimestampFormats(
                                                                                              Collections.emptyMap())
                                                                                          .protocolUnmarshallDependencies(
                                                                                              JsonProtocolUnmarshaller
                                                                                                  .defaultProtocolUnmarshallDependencies())
                                                                                          .build())
                                        .jsonFactory(new JsonFactory())
                                        .errorMessageParser((response, content) -> "error message")
                                        .errorCodeParser((response, content) -> "ErrorCode")
                                        .defaultExceptionSupplier(AwsServiceException::builder)
                                        .build();

    @Test
    void handle_whenResponseClockSkewIsPresent_usesResponseClockSkew() {
        ExecutionAttributes attributes = operationAttributes()
            .putAttribute(InternalCoreExecutionAttribute.RESPONSE_CLOCK_SKEW, RESPONSE_CLOCK_SKEW);

        AwsServiceException exception = unmarshaller.handle(response(), attributes);

        assertThat(exception.toBuilder().clockSkew()).isEqualTo(RESPONSE_CLOCK_SKEW);
    }

    @Test
    void handle_whenOnlyOperationClockSkewIsPresent_doesNotUseOperationClockSkew() {
        AwsServiceException exception = unmarshaller.handle(response(), operationAttributes());

        assertThat(exception.toBuilder().clockSkew()).isNull();
    }

    private ExecutionAttributes operationAttributes() {
        return new ExecutionAttributes()
            .putAttribute(SdkExecutionAttribute.TIME_OFFSET, 600)
            .putAttribute(InternalCoreExecutionAttribute.ATTEMPT_TIME_OFFSET, OPERATION_CLOCK_SKEW);
    }

    private SdkHttpFullResponse response() {
        return SdkHttpFullResponse.builder()
                                  .statusCode(400)
                                  .content(AbortableInputStream.create(SdkBytes.fromUtf8String("{}").asInputStream()))
                                  .build();
    }
}
