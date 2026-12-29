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


package software.amazon.awssdk.services.rpcv2cbor;

import static org.assertj.core.api.Assertions.assertThat;

import io.reactivex.Flowable;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.eventstream.MessageDecoder;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.protocolsmithyrpcv2.ProtocolSmithyrpcv2AsyncClient;
import software.amazon.awssdk.services.protocolsmithyrpcv2.model.DuplexEventStreamResponseHandler;
import software.amazon.awssdk.services.protocolsmithyrpcv2.model.InputEventStream;
import software.amazon.awssdk.services.protocolsmithyrpcv2.model.OutputStreamNoInputResponseHandler;
import software.amazon.awssdk.testutils.service.http.MockAsyncHttpClient;

class RpcV2CborEventStreamTest {
    private static final String EVENT_STREAM_CONTENT_TYPE = "application/vnd.amazon.eventstream";

    private MockAsyncHttpClient mockHttpClient;
    private ProtocolSmithyrpcv2AsyncClient client;

    @BeforeEach
    void setup() {
        mockHttpClient = new MockAsyncHttpClient();
        mockHttpClient.stubNextResponse(HttpExecuteResponse.builder()
                                                           .response(SdkHttpResponse.builder().statusCode(200).build())
                                                           .build());
        client = ProtocolSmithyrpcv2AsyncClient.builder()
                                               .region(Region.US_WEST_2)
                                               .credentialsProvider(StaticCredentialsProvider.create(
                                                   AwsBasicCredentials.create("akid", "skid")))
                                               .httpClient(mockHttpClient)
                                               .build();
    }

    @AfterEach
    void teardown() {
        client.close();
        mockHttpClient.close();
    }

    @Test
    void duplexEventStream_sendsEventStreamAcceptAndMarshallsEvents() {
        Flowable<InputEventStream> events = Flowable.just(
            InputEventStream.messageEventBuilder().message("hello").build(),
            InputEventStream.emptyEventBuilder().build(),
            InputEventStream.headerOnlyEventBuilder().id("event-id").build());

        client.duplexEventStream(r -> {}, events, DuplexEventStreamResponseHandler.builder()
                                                                                  .subscriber(e -> { })
                                                                                  .build())
              .join();

        assertThat(mockHttpClient.getLastRequest().firstMatchingHeader("Accept")).hasValue(EVENT_STREAM_CONTENT_TYPE);

        List<Message> sentEvents = decodeSentEvents();
        assertThat(sentEvents).hasSize(4);

        Message initialRequest = sentEvents.get(0);
        assertThat(initialRequest.getHeaders().get(":event-type").getString()).isEqualTo("initial-request");
        assertThat(initialRequest.getHeaders().get(":content-type").getString()).isEqualTo("application/cbor");
        assertThat(initialRequest.getPayload()).containsExactly(0xBF, 0xFF);

        Message messageEvent = sentEvents.get(1);
        assertThat(messageEvent.getHeaders().get(":event-type").getString()).isEqualTo("MessageEvent");
        assertThat(messageEvent.getHeaders().get(":content-type").getString()).isEqualTo("application/cbor");
        assertThat(messageEvent.getPayload()).containsExactly(0xBF,
                                                              0x67, 'm', 'e', 's', 's', 'a', 'g', 'e',
                                                              0x65, 'h', 'e', 'l', 'l', 'o',
                                                              0xFF);

        Message emptyEvent = sentEvents.get(2);
        assertThat(emptyEvent.getHeaders().get(":event-type").getString()).isEqualTo("EmptyEvent");
        assertThat(emptyEvent.getHeaders()).doesNotContainKey(":content-type");
        assertThat(emptyEvent.getPayload()).isEmpty();

        Message headerOnlyEvent = sentEvents.get(3);
        assertThat(headerOnlyEvent.getHeaders().get(":event-type").getString()).isEqualTo("HeaderOnlyEvent");
        assertThat(headerOnlyEvent.getHeaders().get("id").getString()).isEqualTo("event-id");
        assertThat(headerOnlyEvent.getHeaders()).doesNotContainKey(":content-type");
        assertThat(headerOnlyEvent.getPayload()).isEmpty();
    }

    @Test
    void inputStreamOnly_sendsCborAccept() {
        client.inputStreamOnly(r -> {}, Flowable.just(InputEventStream.emptyEventBuilder().build())).join();

        assertThat(mockHttpClient.getLastRequest().firstMatchingHeader("Accept")).hasValue("application/cbor");
    }

    @Test
    void outputStreamNoInput_sendsEventStreamAccept() {
        client.outputStreamNoInput(r -> {}, OutputStreamNoInputResponseHandler.builder()
                                                                              .subscriber(e -> { })
                                                                              .build())
              .join();

        assertThat(mockHttpClient.getLastRequest().firstMatchingHeader("Accept")).hasValue(EVENT_STREAM_CONTENT_TYPE);
    }

    private List<Message> decodeSentEvents() {
        MessageDecoder signedFrameDecoder = new MessageDecoder();
        signedFrameDecoder.feed(ByteBuffer.wrap(mockHttpClient.getStreamingPayload().get()));

        MessageDecoder eventDecoder = new MessageDecoder();
        for (Message signedFrame : signedFrameDecoder.getDecodedMessages()) {
            eventDecoder.feed(signedFrame.getPayload());
        }
        return new ArrayList<>(eventDecoder.getDecodedMessages());
    }
}
