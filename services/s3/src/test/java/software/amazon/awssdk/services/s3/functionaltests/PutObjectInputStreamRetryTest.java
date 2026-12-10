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

package software.amazon.awssdk.services.s3.functionaltests;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.async.AsyncRequestBodyFromInputStreamConfiguration;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.exception.ApiCallAttemptTimeoutException;
import software.amazon.awssdk.core.exception.NonRetryableException;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.core.internal.async.InputStreamWithExecutorAsyncRequestBody;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.http.crt.AwsCrtAsyncHttpClient;
import software.amazon.awssdk.http.nio.netty.NettyNioAsyncHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.utils.ThreadFactoryBuilder;

/**
 * An S3 {@code putObject} from {@code fromInputStream} whose first attempt times out while its writer is blocked in the
 * caller's {@code read()}. Unless a test says otherwise, the blocked read is released once the retry has
 * subscribed, and the retry's writer starts once the first attempt's writer has exited.
 * <p>
 * Every stream byte at offset {@code 4k} starts the big-endian int {@code 4k}, so a received body names the stream offsets
 * it came from. A {@code null} content length is covered at the body level only: S3 {@code putObject} on these clients rejects
 * it before writing ("Content-Length header must be specified").
 */
@WireMockTest
class PutObjectInputStreamRetryTest {
    private static final int CHUNK = 16 * 1024;
    private static final int STREAM_LENGTH = 4 * CHUNK;
    private static final long CONTENT_LENGTH = 3L * CHUNK;
    private static final long AWAIT_SECONDS = 15;
    private static final long CALL_TIMEOUT_SECONDS = 40;
    private static final int MAX_ATTEMPTS = 3;
    private static final byte[] DATA = offsetEncodedBytes(STREAM_LENGTH);

    private AttemptGatedExecutor executor;
    private StallingStream stream;
    private ExecutorService driverThread;
    private SdkAsyncHttpClient httpClient;
    private S3AsyncClient s3;

    @BeforeEach
    void setUp() {
        executor = new AttemptGatedExecutor();
        stream = new StallingStream(DATA, CHUNK);
        driverThread = Executors.newSingleThreadExecutor(daemonThreads("test-retry-driver").build());
        stubFor(put(anyUrl()).willReturn(aResponse().withStatus(200).withHeader("ETag", "\"etag\"")));
    }

    @AfterEach
    void tearDown() {
        stream.release();
        executor.openAllGates();
        executor.shutdownNow();
        driverThread.shutdownNow();
        if (s3 != null) {
            s3.close();
        }
        if (httpClient != null) {
            httpClient.close();
        }
    }

    static Stream<Arguments> httpClients() {
        Supplier<SdkAsyncHttpClient> netty = () -> NettyNioAsyncHttpClient.builder().build();
        Supplier<SdkAsyncHttpClient> crt = () -> AwsCrtAsyncHttpClient.builder().build();
        return Stream.of(Arguments.of("netty", netty),
                         Arguments.of("crt", crt));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("httpClients")
    @Timeout(90)
    void putObject_whenAttemptTimesOutWhileWriterBlockedInRead_retryUploadsStreamFromMark(
        String name, Supplier<SdkAsyncHttpClient> httpClientFactory, WireMockRuntimeInfo wm) throws Exception {
        s3 = client(httpClientFactory, wm, Duration.ofSeconds(1));

        CompletableFuture<PutObjectResponse> call =
            s3.putObject(r -> r.bucket("bucket").key("key"), AsyncRequestBody.fromInputStream(stream, CONTENT_LENGTH, executor));
        CompletableFuture<Void> retryDriver = CompletableFuture.runAsync(() -> {
            stream.awaitStalled();
            executor.awaitSubmitted(1);
            stream.release();
            executor.awaitExited(0);
            executor.openGate(1);
        }, driverThread);
        Throwable callError = call.handle((r, e) -> e).get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);

        assertAcceptedBodyIsStreamFromMark(callError, wm, retryDriver);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("httpClients")
    @Timeout(90)
    void putObject_whenBufferedStreamAndAttemptTimesOutWhileWriterBlockedInRead_retryUploadsStreamFromMark(
        String name, Supplier<SdkAsyncHttpClient> httpClientFactory, WireMockRuntimeInfo wm) throws Exception {
        s3 = client(httpClientFactory, wm, Duration.ofSeconds(1));

        CompletableFuture<PutObjectResponse> call =
            s3.putObject(r -> r.bucket("bucket").key("key"),
                         AsyncRequestBody.fromInputStream(new BufferedInputStream(stream, CHUNK), CONTENT_LENGTH, executor));
        CompletableFuture<Void> retryDriver = CompletableFuture.runAsync(() -> {
            stream.awaitStalled();
            stream.awaitInterruptedWhileStalled();
            stream.release();
            executor.awaitExited(0);
            executor.openGate(1);
        }, driverThread);
        Throwable callError = call.handle((r, e) -> e).get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);

        assertAcceptedBodyIsStreamFromMark(callError, wm, retryDriver);
    }

    /**
     * The body is built with a 200 ms retry wait instead of the production 10 seconds. The attempt timeout is longer than that
     * wait, so the retry ends on the wait rather than on its own attempt timeout.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("httpClients")
    @Timeout(90)
    void putObject_whenPreviousReadNeverReturns_failsWithNonRetryableExceptionAfterTwoAttempts(
        String name, Supplier<SdkAsyncHttpClient> httpClientFactory, WireMockRuntimeInfo wm) throws Exception {
        AttemptCounter attempts = new AttemptCounter();
        s3 = client(httpClientFactory, wm, Duration.ofMillis(1500), attempts);
        executor.openGate(1);
        AsyncRequestBody body = new InputStreamWithExecutorAsyncRequestBody(
            AsyncRequestBodyFromInputStreamConfiguration.builder()
                                                        .inputStream(stream)
                                                        .contentLength(CONTENT_LENGTH)
                                                        .executor(executor)
                                                        .build(),
            Duration.ofMillis(200));

        Throwable callError = s3.putObject(r -> r.bucket("bucket").key("key"), body)
                                .handle((r, e) -> e)
                                .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);

        assertThat(rootCause(callError))
            .as(causeChain(callError))
            .isInstanceOf(NonRetryableException.class)
            .hasMessageContaining("did not return within 200 milliseconds, so the stream could not be reset safely");
        assertThat(attempts.count()).as(causeChain(callError)).isEqualTo(2);
    }

    /**
     * Each attempt reads its first chunk, then its second read does not return until that attempt has timed out and the next
     * attempt's writer task has been submitted. The second attempt's writer starts only after the first attempt's writer has
     * exited, as in the other tests.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("httpClients")
    @Timeout(90)
    void putObject_whenEveryAttemptTimesOutInSlowRead_everyRetryResetsAndCallFailsWithAttemptTimeout(
        String name, Supplier<SdkAsyncHttpClient> httpClientFactory, WireMockRuntimeInfo wm) throws Exception {
        AttemptCounter attempts = new AttemptCounter();
        s3 = client(httpClientFactory, wm, o -> o.apiCallAttemptTimeout(Duration.ofMillis(500))
                                                 .retryStrategy(b -> b.maxAttempts(MAX_ATTEMPTS))
                                                 .addExecutionInterceptor(attempts));
        SlowSecondReadStream slowStream = new SlowSecondReadStream(DATA, executor);
        RecordingRequestBody body = new RecordingRequestBody(AsyncRequestBody.fromInputStream(slowStream, CONTENT_LENGTH,
                                                                                               executor));
        CompletableFuture<Void> retryDriver = CompletableFuture.runAsync(() -> {
            executor.awaitExited(0);
            executor.openGate(1);
        }, driverThread);

        Throwable callError;
        try {
            callError = s3.putObject(r -> r.bucket("bucket").key("key"), body)
                          .handle((r, e) -> e)
                          .get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } finally {
            slowStream.release();
        }

        String observed = causeChain(callError) + "; retry driver " + (retryDriver.isDone() ? "finished" : "still waiting")
                          + "; sent per attempt " + body.sentRanges();
        assertThat(rootCause(callError)).as(observed).isInstanceOf(ApiCallAttemptTimeoutException.class);
        assertThat(attempts.count()).as(observed).isEqualTo(MAX_ATTEMPTS);
        assertThat(body.sent()).as(observed).hasSize(MAX_ATTEMPTS);
        for (byte[] sent : body.sent()) {
            assertThat(Arrays.equals(sent, Arrays.copyOfRange(DATA, 0, sent.length))).as(observed).isTrue();
        }
        assertThat(slowStream.resetCount()).as(observed).isEqualTo(MAX_ATTEMPTS - 1);
    }

    private S3AsyncClient client(Supplier<SdkAsyncHttpClient> httpClientFactory, WireMockRuntimeInfo wm,
                                 Duration attemptTimeout, ExecutionInterceptor... interceptors) {
        return client(httpClientFactory, wm, o -> o.apiCallAttemptTimeout(attemptTimeout)
                                                   .executionInterceptors(Arrays.asList(interceptors)));
    }

    private S3AsyncClient client(Supplier<SdkAsyncHttpClient> httpClientFactory, WireMockRuntimeInfo wm,
                                 Consumer<ClientOverrideConfiguration.Builder> overrides) {
        httpClient = httpClientFactory.get();
        return S3AsyncClient.builder()
                            .region(Region.US_WEST_2)
                            .endpointOverride(URI.create(wm.getHttpBaseUrl()))
                            .forcePathStyle(true)
                            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("akid", "skid")))
                            .httpClient(httpClient)
                            .overrideConfiguration(overrides)
                            .build();
    }

    private void assertAcceptedBodyIsStreamFromMark(Throwable callError, WireMockRuntimeInfo wm,
                                                    CompletableFuture<Void> retryDriver) {
        List<ServeEvent> puts = wm.getWireMock().getServeEvents().stream()
                                  .filter(e -> "PUT".equals(e.getRequest().getMethod().getName()))
                                  .sorted(Comparator.comparing(e -> e.getRequest().getLoggedDate()))
                                  .collect(Collectors.toList());
        String observed = describe(callError, puts, executor.submissionCount(), stream.stallCount(), retryDriver);

        assertThat(callError).as(observed).isNull();
        DecodedBody accepted = decodeAwsChunked(puts.get(puts.size() - 1).getRequest().getBody());
        assertThat(accepted.data).as(observed).isEqualTo(Arrays.copyOfRange(DATA, 0, (int) CONTENT_LENGTH));
        assertThat(accepted.crc32Trailer).as(observed).isEqualTo(crc32(accepted.data));
    }

    private static Throwable rootCause(Throwable t) {
        Throwable root = t;
        while (root != null && root.getCause() != null) {
            root = root.getCause();
        }
        return root;
    }

    private static String describe(Throwable callError, List<ServeEvent> puts, int writerSubmissions, long stalls,
                                   CompletableFuture<Void> retryDriver) {
        StringBuilder result = new StringBuilder();
        result.append("call ").append(callError == null ? "succeeded" : "failed: " + causeChain(callError));
        result.append("; writer tasks submitted: ").append(writerSubmissions);
        result.append("; reads stalled: ").append(stalls);
        result.append("; retry driver ").append(retryDriver.isDone() ? "finished" : "still waiting");
        result.append("; PUT requests received: ").append(puts.size());
        for (int i = 0; i < puts.size(); i++) {
            ServeEvent event = puts.get(i);
            DecodedBody body = decodeAwsChunked(event.getRequest().getBody());
            result.append("\n  #").append(i + 1)
                  .append(" status ").append(event.getResponse().getStatus())
                  .append(", content-encoding ").append(event.getRequest().getHeader("Content-Encoding"))
                  .append(", x-amz-decoded-content-length ").append(event.getRequest().getHeader("x-amz-decoded-content-length"))
                  .append(", decoded ").append(body.data.length).append(" bytes, ranges ").append(ranges(body.data))
                  .append(", trailer crc32 ").append(body.crc32Trailer)
                  .append(", crc32 of decoded bytes ").append(crc32(body.data));
        }
        return result.toString();
    }

    private static String causeChain(Throwable t) {
        StringBuilder chain = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            chain.append(chain.length() == 0 ? "" : " <- ").append(c.getClass().getSimpleName()).append('(')
                 .append(c.getMessage()).append(')');
        }
        return chain.toString();
    }

    private static byte[] offsetEncodedBytes(int length) {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        for (int offset = 0; offset < length; offset += Integer.BYTES) {
            buffer.putInt(offset);
        }
        return buffer.array();
    }

    private static String ranges(byte[] body) {
        ByteBuffer buffer = ByteBuffer.wrap(body);
        StringBuilder result = new StringBuilder();
        int start = -1;
        int previous = -1;
        while (buffer.remaining() >= Integer.BYTES) {
            int offset = buffer.getInt();
            if (offset != previous + Integer.BYTES || start < 0) {
                appendRange(result, start, previous);
                start = offset;
            }
            previous = offset;
        }
        appendRange(result, start, previous);
        return result.length() == 0 ? "(none)" : result.toString();
    }

    private static void appendRange(StringBuilder result, int start, int lastOffset) {
        if (start >= 0) {
            result.append(result.length() == 0 ? "" : " + ").append('[').append(start).append(", ")
                  .append(lastOffset + Integer.BYTES).append(')');
        }
    }

    private static String crc32(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data, 0, data.length);
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
    }

    private static DecodedBody decodeAwsChunked(byte[] raw) {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        String crc32Trailer = null;
        int i = 0;
        while (i < raw.length) {
            int lineEnd = indexOfCrlf(raw, i);
            String sizeLine = new String(raw, i, lineEnd - i, StandardCharsets.US_ASCII);
            int size = Integer.parseInt(sizeLine.split(";")[0].trim(), 16);
            i = lineEnd + 2;
            if (size == 0) {
                break;
            }
            data.write(raw, i, Math.min(size, raw.length - i));
            i += size + 2;
        }
        while (i < raw.length) {
            int lineEnd = indexOfCrlf(raw, i);
            String line = new String(raw, i, lineEnd - i, StandardCharsets.US_ASCII);
            if (line.toLowerCase().startsWith("x-amz-checksum-crc32:")) {
                crc32Trailer = line.substring(line.indexOf(':') + 1).trim();
            }
            i = lineEnd + 2;
        }
        return new DecodedBody(data.toByteArray(), crc32Trailer);
    }

    private static int indexOfCrlf(byte[] raw, int from) {
        for (int i = from; i + 1 < raw.length; i++) {
            if (raw[i] == '\r' && raw[i + 1] == '\n') {
                return i;
            }
        }
        return raw.length;
    }

    private static ThreadFactoryBuilder daemonThreads(String prefix) {
        return new ThreadFactoryBuilder().threadNamePrefix(prefix).daemonThreads(true);
    }

    /**
     * Waits ignoring interrupts, then restores the flag, so a wait on a writer thread that the retry interrupts still waits.
     */
    private static void await(CountDownLatch latch, String what) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_SECONDS);
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    if (latch.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                        return;
                    }
                    throw new AssertionError("Timed out waiting for " + what);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static final class AttemptCounter implements ExecutionInterceptor {
        private final AtomicInteger attempts = new AtomicInteger();

        @Override
        public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes executionAttributes) {
            attempts.incrementAndGet();
        }

        int count() {
            return attempts.get();
        }
    }

    private static final class DecodedBody {
        private final byte[] data;
        private final String crc32Trailer;

        private DecodedBody(byte[] data, String crc32Trailer) {
            this.data = data;
            this.crc32Trailer = crc32Trailer;
        }
    }

    /**
     * A mark/reset stream over a byte array whose {@code reset()} does not wait for an in-flight {@code read()}. The first read
     * that starts at {@code stallOffset} blocks until {@link #release()}, ignoring interrupts, then reads from wherever the
     * position is at that moment.
     */
    private static final class StallingStream extends InputStream {
        private final byte[] data;
        private final int stallOffset;
        private final AtomicBoolean stallArmed = new AtomicBoolean(true);
        private final CountDownLatch stalled = new CountDownLatch(1);
        private final CountDownLatch interruptedWhileStalled = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);
        private volatile int position;
        private volatile int markPosition;

        private StallingStream(byte[] data, int stallOffset) {
            this.data = data;
            this.stallOffset = stallOffset;
        }

        void awaitStalled() {
            await(stalled, "the stream read to stall");
        }

        void awaitInterruptedWhileStalled() {
            await(interruptedWhileStalled, "the stalled read to be interrupted");
        }

        long stallCount() {
            return 1 - stalled.getCount();
        }

        void release() {
            released.countDown();
        }

        @Override
        public int read() {
            byte[] one = new byte[1];
            return read(one, 0, 1) == -1 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (position == stallOffset && stallArmed.compareAndSet(true, false)) {
                stalled.countDown();
                blockIgnoringInterrupts();
            }
            int start = position;
            if (start >= data.length) {
                return -1;
            }
            int n = Math.min(len, data.length - start);
            System.arraycopy(data, start, b, off, n);
            position = start + n;
            return n;
        }

        @Override
        public int available() {
            return 0;
        }

        private void blockIgnoringInterrupts() {
            boolean interrupted = false;
            while (true) {
                try {
                    if (!released.await(AWAIT_SECONDS * 4, TimeUnit.SECONDS)) {
                        throw new AssertionError("The stalled read was never released");
                    }
                    break;
                } catch (InterruptedException e) {
                    interrupted = true;
                    interruptedWhileStalled.countDown();
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public boolean markSupported() {
            return true;
        }

        @Override
        public void mark(int readLimit) {
            markPosition = position;
        }

        @Override
        public void reset() {
            position = markPosition;
        }
    }

    /**
     * Records the bytes each subscription, that is each attempt, passes downstream.
     */
    private static final class RecordingRequestBody implements AsyncRequestBody {
        private final AsyncRequestBody delegate;
        private final List<ByteArrayOutputStream> attempts = new CopyOnWriteArrayList<>();

        private RecordingRequestBody(AsyncRequestBody delegate) {
            this.delegate = delegate;
        }

        List<byte[]> sent() {
            return attempts.stream().map(RecordingRequestBody::copy).collect(Collectors.toList());
        }

        String sentRanges() {
            return sent().stream().map(PutObjectInputStreamRetryTest::ranges).collect(Collectors.toList()).toString();
        }

        @Override
        public Optional<Long> contentLength() {
            return delegate.contentLength();
        }

        @Override
        public String body() {
            return delegate.body();
        }

        @Override
        public void subscribe(Subscriber<? super ByteBuffer> subscriber) {
            ByteArrayOutputStream sent = new ByteArrayOutputStream();
            attempts.add(sent);
            delegate.subscribe(new Subscriber<ByteBuffer>() {
                @Override
                public void onSubscribe(Subscription subscription) {
                    subscriber.onSubscribe(subscription);
                }

                @Override
                public void onNext(ByteBuffer buffer) {
                    ByteBuffer copy = buffer.duplicate();
                    byte[] bytes = new byte[copy.remaining()];
                    copy.get(bytes);
                    synchronized (sent) {
                        sent.write(bytes, 0, bytes.length);
                    }
                    subscriber.onNext(buffer);
                }

                @Override
                public void onError(Throwable t) {
                    subscriber.onError(t);
                }

                @Override
                public void onComplete() {
                    subscriber.onComplete();
                }
            });
        }

        private static byte[] copy(ByteArrayOutputStream sent) {
            synchronized (sent) {
                return sent.toByteArray();
            }
        }
    }

    /**
     * A mark/reset stream over a byte array whose second read after each mark or reset blocks until a newer writer task has
     * been submitted, ignoring interrupts. When no newer writer can follow, that read blocks until {@link #release()}.
     */
    private static final class SlowSecondReadStream extends InputStream {
        private final byte[] data;
        private final AttemptGatedExecutor executor;
        private final AtomicInteger readsSinceReset = new AtomicInteger();
        private final AtomicInteger resets = new AtomicInteger();
        private final CountDownLatch released = new CountDownLatch(1);
        private volatile int position;
        private volatile int markPosition;

        private SlowSecondReadStream(byte[] data, AttemptGatedExecutor executor) {
            this.data = data;
            this.executor = executor;
        }

        int resetCount() {
            return resets.get();
        }

        void release() {
            released.countDown();
        }

        @Override
        public int read() {
            byte[] one = new byte[1];
            return read(one, 0, 1) == -1 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (readsSinceReset.incrementAndGet() == 2) {
                int writersSubmitted = executor.submissionCount();
                if (writersSubmitted < MAX_ATTEMPTS) {
                    executor.awaitSubmitted(writersSubmitted);
                } else {
                    await(released, "the test to release the last attempt's read");
                }
            }
            int start = position;
            if (start >= data.length) {
                return -1;
            }
            int n = Math.min(len, data.length - start);
            System.arraycopy(data, start, b, off, n);
            position = start + n;
            return n;
        }

        @Override
        public int available() {
            return 0;
        }

        @Override
        public boolean markSupported() {
            return true;
        }

        @Override
        public void mark(int readLimit) {
            markPosition = position;
            readsSinceReset.set(0);
        }

        @Override
        public void reset() {
            resets.incrementAndGet();
            position = markPosition;
            readsSinceReset.set(0);
        }
    }

    /**
     * Runs each submitted writer task on its own daemon thread. The task submitted second (the first retry) does not start
     * until {@link #openGate(int)}; the others start at once. Cancelling the returned future interrupts the task's thread, as
     * with a JDK executor.
     */
    private static final class AttemptGatedExecutor extends AbstractExecutorService {
        private final ExecutorService threads = Executors.newCachedThreadPool(daemonThreads("test-writer").build());
        private final AtomicInteger submissions = new AtomicInteger();
        private final List<CountDownLatch> gates = Arrays.asList(new CountDownLatch(0), new CountDownLatch(1),
                                                                 new CountDownLatch(0));
        private final List<CountDownLatch> submitted = Arrays.asList(new CountDownLatch(1), new CountDownLatch(1),
                                                                     new CountDownLatch(1));
        private final List<CountDownLatch> exited = Arrays.asList(new CountDownLatch(1), new CountDownLatch(1),
                                                                  new CountDownLatch(1));

        int submissionCount() {
            return submissions.get();
        }

        void openGate(int attempt) {
            gates.get(attempt).countDown();
        }

        void openAllGates() {
            gates.forEach(CountDownLatch::countDown);
        }

        void awaitSubmitted(int attempt) {
            await(submitted.get(attempt), "writer " + attempt + " to be submitted");
        }

        void awaitExited(int attempt) {
            await(exited.get(attempt), "writer " + attempt + " to exit");
        }

        @Override
        public void execute(Runnable command) {
            int attempt = Math.min(submissions.getAndIncrement(), gates.size() - 1);
            submitted.get(attempt).countDown();
            threads.execute(() -> {
                try {
                    gates.get(attempt).await();
                    command.run();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    exited.get(attempt).countDown();
                }
            });
        }

        @Override
        public void shutdown() {
            threads.shutdown();
        }

        @Override
        public List<Runnable> shutdownNow() {
            return threads.shutdownNow();
        }

        @Override
        public boolean isShutdown() {
            return threads.isShutdown();
        }

        @Override
        public boolean isTerminated() {
            return threads.isTerminated();
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
            return threads.awaitTermination(timeout, unit);
        }
    }
}
