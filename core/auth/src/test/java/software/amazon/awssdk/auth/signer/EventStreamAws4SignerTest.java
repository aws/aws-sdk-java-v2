package software.amazon.awssdk.auth.signer;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import io.reactivex.Flowable;
import java.net.URI;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.signer.internal.SignerTestUtils;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.eventstream.MessageDecoder;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.regions.Region;

public class EventStreamAws4SignerTest {
    /**
     * Verify that when an event stream is open from one day to the next, the signature is properly signed for the day of the
     * event.
     */
    @Test
    public void openStreamEventSignaturesCanRollOverBetweenDays() {
        EventStreamAws4Signer signer = EventStreamAws4Signer.create();

        Region region = Region.US_WEST_2;
        AwsCredentials credentials = AwsBasicCredentials.create("a", "s");
        String signingName = "name";
        AdjustableClock clock = new AdjustableClock();
        clock.time = Instant.parse("2020-01-01T23:59:59Z");

        SdkHttpFullRequest initialRequest = SdkHttpFullRequest.builder()
                                                              .uri(URI.create("http://localhost:8080"))
                                                              .method(SdkHttpMethod.GET)
                                                              .build();
        SdkHttpFullRequest signedRequest = SignerTestUtils.signRequest(signer, initialRequest, credentials, signingName, clock,
                                                                       region.id());

        ByteBuffer event = new Message(Collections.emptyMap(), "foo".getBytes(UTF_8)).toByteBuffer();

        Callable<ByteBuffer> lastEvent = () -> {
            clock.time = Instant.parse("2020-01-02T00:00:00Z");
            return event;
        };

        AsyncRequestBody requestBody = AsyncRequestBody.fromPublisher(Flowable.concatArray(Flowable.just(event),
                                                                                           Flowable.fromCallable(lastEvent)));

        AsyncRequestBody signedBody = SignerTestUtils.signAsyncRequest(signer, signedRequest, requestBody, credentials,
                                                                       signingName, clock, region.id());

        List<Message> signedMessages = readMessages(signedBody);
        assertThat(signedMessages.size()).isEqualTo(3);

        Map<String, HeaderValue> firstMessageHeaders = signedMessages.get(0).getHeaders();
        assertThat(firstMessageHeaders.get(":date").getTimestamp()).isEqualTo("2020-01-01T23:59:59Z");
        assertThat(Base64.getEncoder().encodeToString(firstMessageHeaders.get(":chunk-signature").getByteArray()))
            .isEqualTo("EFt7ZU043r/TJE8U+1GxJXscmNxoqmIdGtUIl8wE9u0=");

        Map<String, HeaderValue> lastMessageHeaders = signedMessages.get(2).getHeaders();
        assertThat(lastMessageHeaders.get(":date").getTimestamp()).isEqualTo("2020-01-02T00:00:00Z");
        assertThat(Base64.getEncoder().encodeToString(lastMessageHeaders.get(":chunk-signature").getByteArray()))
            .isEqualTo("UTRGo0D7BQytiVkH1VofR/8f3uFsM4V5QR1A8grr1+M=");

    }

    @Test
    public void signedFrame_heapBufferWithWindow_signsAndSendsOnlyRemainingBytes() {
        byte[] exact = "foo".getBytes(UTF_8);
        byte[] backing = "XXfooYYYYYY".getBytes(UTF_8);
        ByteBuffer windowed = ByteBuffer.wrap(backing, 2, 3);

        assertSameFrameAsExactArray(windowed, exact);
        assertThat(windowed.position()).isEqualTo(2);
        assertThat(windowed.limit()).isEqualTo(5);
    }

    @Test
    public void signedFrame_slicedBuffer_signsAndSendsOnlyRemainingBytes() {
        byte[] exact = "foo".getBytes(UTF_8);
        ByteBuffer source = ByteBuffer.wrap("XXXXfooYYYYY".getBytes(UTF_8));
        source.position(4);
        ByteBuffer slice = source.slice();
        slice.limit(3);
        assertThat(slice.arrayOffset()).isEqualTo(4);

        assertSameFrameAsExactArray(slice, exact);
    }

    @Test
    public void signedFrame_directBuffer_signsAndSendsRemainingBytes() {
        byte[] exact = "foo".getBytes(UTF_8);
        ByteBuffer direct = ByteBuffer.allocateDirect(exact.length);
        direct.put(exact);
        direct.flip();

        assertSameFrameAsExactArray(direct, exact);
    }

    @Test
    public void signedFrame_readOnlyBuffer_signsAndSendsRemainingBytes() {
        byte[] exact = "foo".getBytes(UTF_8);
        ByteBuffer readOnly = ByteBuffer.wrap(exact.clone()).asReadOnlyBuffer();

        assertSameFrameAsExactArray(readOnly, exact);
    }

    private void assertSameFrameAsExactArray(ByteBuffer event, byte[] exact) {
        Message expected = signSingleEvent(ByteBuffer.wrap(exact));
        Message actual = signSingleEvent(event);

        assertThat(actual.getPayload()).isEqualTo(exact);
        assertThat(actual.getHeaders().get(":chunk-signature").getByteArray())
            .isEqualTo(expected.getHeaders().get(":chunk-signature").getByteArray());
    }

    private Message signSingleEvent(ByteBuffer event) {
        EventStreamAws4Signer signer = EventStreamAws4Signer.create();
        Region region = Region.US_WEST_2;
        AwsCredentials credentials = AwsBasicCredentials.create("a", "s");
        String signingName = "name";
        AdjustableClock clock = new AdjustableClock();
        clock.time = Instant.parse("2020-01-01T23:59:59Z");

        SdkHttpFullRequest initialRequest = SdkHttpFullRequest.builder()
                                                              .uri(URI.create("http://localhost:8080"))
                                                              .method(SdkHttpMethod.GET)
                                                              .build();
        SdkHttpFullRequest signedRequest = SignerTestUtils.signRequest(signer, initialRequest, credentials, signingName, clock,
                                                                       region.id());

        AsyncRequestBody requestBody = AsyncRequestBody.fromPublisher(Flowable.just(event));
        AsyncRequestBody signedBody = SignerTestUtils.signAsyncRequest(signer, signedRequest, requestBody, credentials,
                                                                       signingName, clock, region.id());

        List<Message> signedMessages = readMessages(signedBody);
        assertThat(signedMessages.size()).isEqualTo(2);
        return signedMessages.get(0);
    }

    private List<Message> readMessages(AsyncRequestBody signedBody) {
        MessageDecoder decoder = new MessageDecoder();
        Flowable.fromPublisher(signedBody).blockingForEach(x -> decoder.feed(x.array()));
        return decoder.getDecodedMessages();
    }

    private static class AdjustableClock extends Clock {
        private Instant time;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Instant instant() {
            return time;
        }
    }

}