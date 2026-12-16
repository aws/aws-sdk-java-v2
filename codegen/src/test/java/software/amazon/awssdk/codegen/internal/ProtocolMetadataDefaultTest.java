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

package software.amazon.awssdk.codegen.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.codegen.model.intermediate.Protocol;
import software.amazon.awssdk.codegen.model.intermediate.ShapeMarshaller;
import software.amazon.awssdk.protocols.json.BaseAwsJsonProtocolFactory;

public class ProtocolMetadataDefaultTest {

    @Test
    public void protocolMetadata_rpcV2CborWithEventStreamOutput_setsEventStreamAcceptHeader() {
        ShapeMarshaller marshaller = new ShapeMarshaller();
        marshaller.setHasEventStreamOutput(true);

        ProtocolMetadataConstants constants = ProtocolMetadataDefault.from(Protocol.SMITHY_RPC_V2_CBOR)
                                                                     .protocolMetadata(marshaller);

        assertThat(constants.get(BaseAwsJsonProtocolFactory.HTTP_EXTRA_HEADERS))
            .containsExactly(entry("smithy-protocol", "rpc-v2-cbor"),
                             entry("Accept", "application/vnd.amazon.eventstream"));
    }

    @Test
    public void protocolMetadata_rpcV2CborWithoutEventStreamOutput_doesNotSetExtraHeaders() {
        ProtocolMetadataConstants constants = ProtocolMetadataDefault.from(Protocol.SMITHY_RPC_V2_CBOR)
                                                                     .protocolMetadata(new ShapeMarshaller());

        assertThat(constants.get(BaseAwsJsonProtocolFactory.HTTP_EXTRA_HEADERS)).isNull();
    }

    @Test
    public void protocolMetadata_otherProtocolWithEventStreamOutput_doesNotSetExtraHeaders() {
        ShapeMarshaller marshaller = new ShapeMarshaller();
        marshaller.setHasEventStreamOutput(true);

        ProtocolMetadataConstants constants = ProtocolMetadataDefault.from(Protocol.AWS_JSON).protocolMetadata(marshaller);

        assertThat(constants.get(BaseAwsJsonProtocolFactory.HTTP_EXTRA_HEADERS)).isNull();
    }
}
