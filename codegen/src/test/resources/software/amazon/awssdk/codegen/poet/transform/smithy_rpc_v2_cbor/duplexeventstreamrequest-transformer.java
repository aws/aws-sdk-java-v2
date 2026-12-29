
package software.amazon.awssdk.services.smithyrpcv2protocol.transform;

import software.amazon.awssdk.annotations.Generated;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.runtime.transform.Marshaller;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.protocols.core.OperationInfo;
import software.amazon.awssdk.protocols.core.ProtocolMarshaller;
import software.amazon.awssdk.protocols.json.BaseAwsJsonProtocolFactory;
import software.amazon.awssdk.services.smithyrpcv2protocol.model.DuplexEventStreamRequest;
import software.amazon.awssdk.utils.MapUtils;
import software.amazon.awssdk.utils.Validate;

/**
 * {@link DuplexEventStreamRequest} Marshaller
 */
@Generated("software.amazon.awssdk:codegen")
@SdkInternalApi
public class DuplexEventStreamRequestMarshaller implements Marshaller<DuplexEventStreamRequest> {
    private static final OperationInfo SDK_OPERATION_BINDING = OperationInfo
            .builder()
            .requestUri("/service/RpcV2Protocol/operation/DuplexEventStream")
            .httpMethod(SdkHttpMethod.POST)
            .hasExplicitPayloadMember(false)
            .hasImplicitPayloadMembers(true)
            .hasPayloadMembers(true)
            .putAdditionalMetadata(BaseAwsJsonProtocolFactory.HTTP_EXTRA_HEADERS,
                    MapUtils.of("smithy-protocol", "rpc-v2-cbor", "Accept", "application/vnd.amazon.eventstream"))
            .hasEventStreamingInput(true).build();

    private final BaseAwsJsonProtocolFactory protocolFactory;

    public DuplexEventStreamRequestMarshaller(BaseAwsJsonProtocolFactory protocolFactory) {
        this.protocolFactory = protocolFactory;
    }

    @Override
    public SdkHttpFullRequest marshall(DuplexEventStreamRequest duplexEventStreamRequest) {
        Validate.paramNotNull(duplexEventStreamRequest, "duplexEventStreamRequest");
        try {
            ProtocolMarshaller<SdkHttpFullRequest> protocolMarshaller = protocolFactory
                    .createProtocolMarshaller(SDK_OPERATION_BINDING);
            return protocolMarshaller.marshall(duplexEventStreamRequest);
        } catch (Exception e) {
            throw SdkClientException.builder().message("Unable to marshall request to JSON: " + e.getMessage()).cause(e).build();
        }
    }
}
