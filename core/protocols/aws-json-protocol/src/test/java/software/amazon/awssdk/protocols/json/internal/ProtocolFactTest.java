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


package software.amazon.awssdk.protocols.json.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.protocols.core.OperationInfo;
import software.amazon.awssdk.protocols.json.AwsJsonProtocol;

public class ProtocolFactTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("generatesBodyCases")
    public void generatesBody(String description, AwsJsonProtocol protocol, OperationInfo info, boolean expected) {
        assertThat(ProtocolFact.from(protocol).generatesBody(info)).isEqualTo(expected);
    }

    private static Stream<Arguments> generatesBodyCases() {
        return Stream.of(
            Arguments.of("rpcV2Cbor event without members",
                         AwsJsonProtocol.SMITHY_RPC_V2_CBOR,
                         OperationInfo.builder().hasEvent(true).hasPayloadMembers(false).build(),
                         false),
            Arguments.of("rpcV2Cbor event with only header members",
                         AwsJsonProtocol.SMITHY_RPC_V2_CBOR,
                         OperationInfo.builder().hasEvent(true).hasPayloadMembers(true).build(),
                         false),
            Arguments.of("rpcV2Cbor event with implicit payload members",
                         AwsJsonProtocol.SMITHY_RPC_V2_CBOR,
                         OperationInfo.builder().hasEvent(true).hasPayloadMembers(true)
                                      .hasImplicitPayloadMembers(true).build(),
                         true),
            Arguments.of("rpcV2Cbor event with explicit payload member",
                         AwsJsonProtocol.SMITHY_RPC_V2_CBOR,
                         OperationInfo.builder().hasEvent(true).hasPayloadMembers(true)
                                      .hasExplicitPayloadMember(true).build(),
                         true),
            Arguments.of("rpcV2Cbor request without payload members",
                         AwsJsonProtocol.SMITHY_RPC_V2_CBOR,
                         OperationInfo.builder().hasPayloadMembers(false).build(),
                         true),
            Arguments.of("rpcV2Cbor request with payload members",
                         AwsJsonProtocol.SMITHY_RPC_V2_CBOR,
                         OperationInfo.builder().hasPayloadMembers(true).build(),
                         true),
            Arguments.of("awsJson event without payload members",
                         AwsJsonProtocol.AWS_JSON,
                         OperationInfo.builder().hasEvent(true).hasPayloadMembers(false).build(),
                         true));
    }
}
