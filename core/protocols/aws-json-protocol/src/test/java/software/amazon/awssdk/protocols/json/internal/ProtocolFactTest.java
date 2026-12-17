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

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.protocols.core.OperationInfo;
import software.amazon.awssdk.protocols.json.AwsJsonProtocol;

public class ProtocolFactTest {

    @Test
    public void generatesBody_rpcV2CborEventWithoutMembers_returnsFalse() {
        OperationInfo event = OperationInfo.builder().hasEvent(true).hasPayloadMembers(false).build();

        assertThat(ProtocolFact.from(AwsJsonProtocol.SMITHY_RPC_V2_CBOR).generatesBody(event)).isFalse();
    }

    @Test
    public void generatesBody_rpcV2CborEventWithOnlyHeaderMembers_returnsFalse() {
        OperationInfo event = OperationInfo.builder().hasEvent(true).hasPayloadMembers(true).build();

        assertThat(ProtocolFact.from(AwsJsonProtocol.SMITHY_RPC_V2_CBOR).generatesBody(event)).isFalse();
    }

    @Test
    public void generatesBody_rpcV2CborEventWithImplicitPayloadMembers_returnsTrue() {
        OperationInfo event = OperationInfo.builder().hasEvent(true).hasPayloadMembers(true)
                                           .hasImplicitPayloadMembers(true).build();

        assertThat(ProtocolFact.from(AwsJsonProtocol.SMITHY_RPC_V2_CBOR).generatesBody(event)).isTrue();
    }

    @Test
    public void generatesBody_rpcV2CborEventWithExplicitPayloadMember_returnsTrue() {
        OperationInfo event = OperationInfo.builder().hasEvent(true).hasPayloadMembers(true)
                                           .hasExplicitPayloadMember(true).build();

        assertThat(ProtocolFact.from(AwsJsonProtocol.SMITHY_RPC_V2_CBOR).generatesBody(event)).isTrue();
    }

    @Test
    public void generatesBody_rpcV2CborRequestWithoutPayloadMembers_returnsTrue() {
        OperationInfo request = OperationInfo.builder().hasPayloadMembers(false).build();

        assertThat(ProtocolFact.from(AwsJsonProtocol.SMITHY_RPC_V2_CBOR).generatesBody(request)).isTrue();
    }

    @Test
    public void generatesBody_rpcV2CborRequestWithPayloadMembers_returnsTrue() {
        OperationInfo request = OperationInfo.builder().hasPayloadMembers(true).build();

        assertThat(ProtocolFact.from(AwsJsonProtocol.SMITHY_RPC_V2_CBOR).generatesBody(request)).isTrue();
    }

    @Test
    public void generatesBody_awsJsonEventWithoutPayloadMembers_returnsTrue() {
        OperationInfo event = OperationInfo.builder().hasEvent(true).hasPayloadMembers(false).build();

        assertThat(ProtocolFact.from(AwsJsonProtocol.AWS_JSON).generatesBody(event)).isTrue();
    }
}
