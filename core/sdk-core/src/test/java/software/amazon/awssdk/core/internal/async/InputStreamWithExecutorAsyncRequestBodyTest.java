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

package software.amazon.awssdk.core.internal.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.BufferedInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.async.AsyncRequestBodyFromInputStreamConfiguration;
import software.amazon.awssdk.core.exception.NonRetryableException;
import software.amazon.awssdk.utils.ThreadFactoryBuilder;
import software.amazon.awssdk.utils.async.ByteBufferStoringSubscriber;
import software.amazon.awssdk.utils.async.ByteBufferStoringSubscriber.TransferResult;

/**
 * Tests for {@link InputStreamWithExecutorAsyncRequestBody}, including retries while the previous attempt's writer is blocked in
 * the caller's {@code read()}.
 * <p>
 * In the retry tests, every stream byte at offset {@code 4k} starts the big-endian int {@code 4k}, so each received chunk names
 * the stream offset it was read from. Unless a test says otherwise, the second attempt's writer is held in the executor until the
 * first attempt's writer has exited, which fixes the order of the two writers' accesses to the shared stream.
 */
class InputStreamWithExecutorAsyncRequestBodyTest {
    private static final int CHUNK = 16 * 1024;
    private static final int STREAM_LENGTH = 4 * CHUNK;
    private static final long CONTENT_LENGTH = 3L * CHUNK;
    private static final Duration SHORT_RESET_WAIT = Duration.ofMillis(200);
    private static final Duration LONG_RESET_WAIT = Duration.ofSeconds(60);
    private static final byte[] DATA = offsetEncodedBytes(STREAM_LENGTH);

    private static ExecutorService customerExecutor;

    private AttemptGatedExecutor executor;
    private StallingResettableInputStream stream;
    private ExecutorService subscribeThread;
    private ForkJoinPool forkJoinPool;

    @BeforeEach
    void setUpRetryFixtures() {
        executor = new AttemptGatedExecutor();
        stream = new StallingResettableInputStream(DATA, CHUNK);
        subscribeThread = Executors.newSingleThreadExecutor(new ThreadFactoryBuilder().threadNamePrefix("test-subscribe")
                                                                                       .daemonThreads(true)
                                                                                       .build());
        forkJoinPool = new ForkJoinPool(4);
    }

    @AfterEach
    void tearDownRetryFixtures() {
        stream.release();
        executor.openAllGates();
        executor.shutdownNow();
        subscribeThread.shutdownNow();
        forkJoinPool.shutdownNow();
    }

    @BeforeAll
    static void setUp() {
        customerExecutor = Executors.newSingleThreadExecutor();
    }

    @AfterAll
    static void tearDown() {
        customerExecutor.shutdownNow();
    }

    static Stream<Arguments> requestBodyFactories() {
        return Stream.of(
            Arguments.of("customerProvidedExecutor",
                         (BiFunction<InputStream, Long, AsyncRequestBody>) (is, len) ->
                             AsyncRequestBody.fromInputStream(is, len, customerExecutor)),
            Arguments.of("sdkManagedExecutor_twoArgOverload",
                         (BiFunction<InputStream, Long, AsyncRequestBody>) AsyncRequestBody::fromInputStream),
            Arguments.of("sdkManagedExecutor_builderWithoutExecutor",
                         (BiFunction<InputStream, Long, AsyncRequestBody>) (is, len) ->
                             AsyncRequestBody.fromInputStream(b -> b.inputStream(is).contentLength(len)))
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("requestBodyFactories")
    @Timeout(10)
    public void dataFromInputStreamIsCopied(String name,
                                            BiFunction<InputStream, Long, AsyncRequestBody> factory) throws Exception {
        PipedOutputStream os = new PipedOutputStream();
        PipedInputStream is = new PipedInputStream(os);

        InputStreamWithExecutorAsyncRequestBody asyncRequestBody =
            (InputStreamWithExecutorAsyncRequestBody) factory.apply(is, 4L);

        ByteBufferStoringSubscriber subscriber = new ByteBufferStoringSubscriber(8);
        asyncRequestBody.subscribe(subscriber);

        os.write(0);
        os.write(1);
        os.write(2);
        os.write(3);
        os.close();

        asyncRequestBody.activeWriteFuture().get();

        ByteBuffer output = ByteBuffer.allocate(8);
        assertThat(subscriber.transferTo(output)).isEqualTo(TransferResult.END_OF_STREAM);
        output.flip();

        assertThat(output.remaining()).isEqualTo(4);
        assertThat(output.get()).isEqualTo((byte) 0);
        assertThat(output.get()).isEqualTo((byte) 1);
        assertThat(output.get()).isEqualTo((byte) 2);
        assertThat(output.get()).isEqualTo((byte) 3);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("requestBodyFactories")
    @Timeout(10)
    public void errorsReadingInputStreamAreForwardedToSubscriber(String name,
                                                                  BiFunction<InputStream, Long, AsyncRequestBody> factory) throws Exception {
        PipedOutputStream os = new PipedOutputStream();
        PipedInputStream is = new PipedInputStream(os);

        is.close();

        InputStreamWithExecutorAsyncRequestBody asyncRequestBody =
            (InputStreamWithExecutorAsyncRequestBody) factory.apply(is, 4L);

        ByteBufferStoringSubscriber subscriber = new ByteBufferStoringSubscriber(8);
        asyncRequestBody.subscribe(subscriber);
        assertThatThrownBy(() -> asyncRequestBody.activeWriteFuture().get()).hasRootCauseInstanceOf(IOException.class);
        assertThatThrownBy(() -> subscriber.transferTo(ByteBuffer.allocate(8))).hasRootCauseInstanceOf(IOException.class);
    }

    static Stream<Arguments> previousSubscriberBehaviors() {
        Consumer<ByteRecordingSubscriber> cancels = ByteRecordingSubscriber::cancel;
        Consumer<ByteRecordingSubscriber> keepsRequesting = s -> { };
        return Stream.of(
            Arguments.of("netty-like previous subscriber cancels", cancels, CONTENT_LENGTH),
            Arguments.of("crt-like previous subscriber keeps requesting", keepsRequesting, CONTENT_LENGTH),
            Arguments.of("netty-like previous subscriber cancels, contentLength null", cancels, null),
            Arguments.of("crt-like previous subscriber keeps requesting, contentLength null", keepsRequesting, null));
    }

    static Stream<Arguments> previousSubscriberBehaviorsWithLength() {
        return previousSubscriberBehaviors().filter(arguments -> arguments.get()[2] != null);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("previousSubscriberBehaviors")
    @Timeout(30)
    void subscribe_whenPreviousWriterBlockedInRead_retryReceivesStreamFromMark(String name,
                                                                                Consumer<ByteRecordingSubscriber> previousAttemptEnds,
                                                                                Long contentLength) {
        AsyncRequestBody body = AsyncRequestBody.fromInputStream(stream, contentLength, executor);
        ByteRecordingSubscriber attempt1 = new ByteRecordingSubscriber();
        body.subscribe(attempt1);
        stream.awaitStalled();
        previousAttemptEnds.accept(attempt1);

        ByteRecordingSubscriber attempt2 = new ByteRecordingSubscriber();
        body.subscribe(attempt2);
        stream.release();
        executor.awaitExited(0);
        executor.openGate(1);
        attempt2.awaitTermination();

        int expectedEnd = contentLength == null ? STREAM_LENGTH : contentLength.intValue();
        assertThat(attempt2.summary()).isEqualTo(ByteRecordingSubscriber.completedSummary(0, expectedEnd));
        assertThat(attempt2.bytes()).isEqualTo(Arrays.copyOfRange(DATA, 0, expectedEnd));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("previousSubscriberBehaviors")
    @Timeout(30)
    void subscribe_whenPreviousWriterBlockedInReadAndRetryWriterRunsConcurrently_retryReceivesStreamFromMark(
        String name, Consumer<ByteRecordingSubscriber> previousAttemptEnds, Long contentLength) {
        AsyncRequestBody body = AsyncRequestBody.fromInputStream(stream, contentLength, executor);
        ByteRecordingSubscriber attempt1 = new ByteRecordingSubscriber();
        body.subscribe(attempt1);
        stream.awaitStalled();
        previousAttemptEnds.accept(attempt1);

        ByteRecordingSubscriber attempt2 = new ByteRecordingSubscriber();
        executor.openGate(1);
        body.subscribe(attempt2);
        stream.release();
        attempt2.awaitTermination();

        int expectedEnd = contentLength == null ? STREAM_LENGTH : contentLength.intValue();
        assertThat(attempt2.summary()).isEqualTo(ByteRecordingSubscriber.completedSummary(0, expectedEnd));
        assertThat(attempt2.bytes()).isEqualTo(Arrays.copyOfRange(DATA, 0, expectedEnd));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("previousSubscriberBehaviorsWithLength")
    @Timeout(30)
    void subscribe_whenForkJoinPoolExecutorDoesNotInterruptPreviousWriter_retryReceivesStreamFromMark(
        String name, Consumer<ByteRecordingSubscriber> previousAttemptEnds, Long contentLength) {
        AsyncRequestBody body = AsyncRequestBody.fromInputStream(stream, contentLength, forkJoinPool);
        ByteRecordingSubscriber attempt1 = new ByteRecordingSubscriber();
        body.subscribe(attempt1);
        stream.awaitStalled();
        previousAttemptEnds.accept(attempt1);

        ByteRecordingSubscriber attempt2 = new ByteRecordingSubscriber();
        body.subscribe(attempt2);
        stream.release();
        attempt2.awaitTermination();

        assertThat(attempt2.summary()).isEqualTo(ByteRecordingSubscriber.completedSummary(0, (int) CONTENT_LENGTH));
        assertThat(attempt2.bytes()).isEqualTo(Arrays.copyOfRange(DATA, 0, (int) CONTENT_LENGTH));
    }

    @Test
    @Timeout(30)
    void subscribe_whenBufferedStreamPreviousWriterBlockedInReadAndKeepsRequesting_retryReceivesStreamFromMark()
        throws Exception {
        AsyncRequestBody body = AsyncRequestBody.fromInputStream(new BufferedInputStream(stream, CHUNK), CONTENT_LENGTH,
                                                                 executor);
        ByteRecordingSubscriber attempt1 = new ByteRecordingSubscriber(1, () -> executor.awaitSubmitted(1));
        body.subscribe(attempt1);
        stream.awaitStalled();

        ByteRecordingSubscriber attempt2 = new ByteRecordingSubscriber();
        CompletableFuture<Void> retrySubscribe = CompletableFuture.runAsync(() -> body.subscribe(attempt2), subscribeThread);
        stream.awaitInterruptedWhileStalled();
        stream.release();
        executor.awaitExited(0);
        executor.openGate(1);
        retrySubscribe.get(UninterruptibleLatches.AWAIT_SECONDS, TimeUnit.SECONDS);
        attempt2.awaitTermination();

        assertThat(attempt2.summary()).isEqualTo(ByteRecordingSubscriber.completedSummary(0, (int) CONTENT_LENGTH));
        assertThat(attempt2.bytes()).isEqualTo(Arrays.copyOfRange(DATA, 0, (int) CONTENT_LENGTH));
    }

    @Test
    @Timeout(30)
    void subscribe_whenBufferedStreamPreviousWriterReadsAgainBeforeRetry_retryReceivesStreamFromMark() {
        AsyncRequestBody body = AsyncRequestBody.fromInputStream(new BufferedInputStream(stream, CHUNK), CONTENT_LENGTH,
                                                                 executor);
        CountDownLatch thirdChunkRead = new CountDownLatch(1);
        ByteRecordingSubscriber attempt1 = new ByteRecordingSubscriber(2, () -> {
            thirdChunkRead.countDown();
            executor.awaitSubmitted(1);
        });
        body.subscribe(attempt1);
        stream.awaitStalled();
        stream.release();
        UninterruptibleLatches.await(thirdChunkRead, "the previous writer to read again");

        ByteRecordingSubscriber attempt2 = new ByteRecordingSubscriber();
        body.subscribe(attempt2);
        executor.awaitExited(0);
        executor.openGate(1);
        attempt2.awaitTermination();

        assertThat(attempt2.summary()).isEqualTo(ByteRecordingSubscriber.completedSummary(0, (int) CONTENT_LENGTH));
        assertThat(attempt2.bytes()).isEqualTo(Arrays.copyOfRange(DATA, 0, (int) CONTENT_LENGTH));
    }

    @Test
    @Timeout(30)
    void subscribe_whenBufferedStreamReadBlocked_returnsWithoutWaitingForRead() {
        AsyncRequestBody body = AsyncRequestBody.fromInputStream(new BufferedInputStream(stream, CHUNK), CONTENT_LENGTH,
                                                                 executor);
        body.subscribe(new ByteRecordingSubscriber());
        stream.awaitStalled();

        assertTimeoutPreemptively(Duration.ofSeconds(UninterruptibleLatches.AWAIT_SECONDS), () -> body.subscribe(new ByteRecordingSubscriber()));
    }

    @Test
    @Timeout(30)
    void subscribe_whenPreviousReadDoesNotReturnWithinWait_retryFailsWithNonRetryableExceptionWithoutResetOrData() {
        AsyncRequestBody body = bodyWithResetWait(SHORT_RESET_WAIT);
        body.subscribe(new ByteRecordingSubscriber());
        stream.awaitStalled();

        ByteRecordingSubscriber attempt2 = new ByteRecordingSubscriber();
        executor.openGate(1);
        body.subscribe(attempt2);
        attempt2.awaitTermination();

        assertThat(attempt2.error())
            .isInstanceOf(NonRetryableException.class)
            .hasMessageContaining("a read of the request input stream by the previous attempt did not return within 200 "
                                  + "milliseconds, so the stream could not be reset safely")
            .hasNoCause();
        assertThat(attempt2.bytes()).isEmpty();
        assertThat(stream.resetCount()).isZero();
    }

    @Test
    @Timeout(30)
    void subscribe_whenRetrySubscriptionCancelledWhileWaiting_retryWriterStopsWithoutResetOrSignal() {
        AsyncRequestBody body = bodyWithResetWait(LONG_RESET_WAIT);
        body.subscribe(new ByteRecordingSubscriber());
        stream.awaitStalled();

        ByteRecordingSubscriber attempt2 = new ByteRecordingSubscriber();
        executor.openGate(1);
        body.subscribe(attempt2);
        executor.awaitStarted(1);
        attempt2.cancel();
        executor.awaitExited(1);

        assertThat(attempt2.summary()).isEqualTo("not terminated, ranges (none)");
        assertThat(stream.resetCount()).isZero();
    }

    @Test
    @Timeout(30)
    void subscribe_whenNewerAttemptSubscribesWhileRetryWaits_newestAttemptReceivesStreamFromMark() {
        AsyncRequestBody body = bodyWithResetWait(LONG_RESET_WAIT);
        body.subscribe(new ByteRecordingSubscriber());
        stream.awaitStalled();

        ByteRecordingSubscriber attempt2 = new ByteRecordingSubscriber();
        executor.openGate(1);
        body.subscribe(attempt2);
        executor.awaitStarted(1);
        ByteRecordingSubscriber attempt3 = new ByteRecordingSubscriber();
        body.subscribe(attempt3);
        executor.awaitExited(1);
        stream.release();
        attempt3.awaitTermination();

        assertThat(attempt2.bytes()).isEmpty();
        assertThat(attempt3.summary()).isEqualTo(ByteRecordingSubscriber.completedSummary(0, (int) CONTENT_LENGTH));
        assertThat(attempt3.bytes()).isEqualTo(Arrays.copyOfRange(DATA, 0, (int) CONTENT_LENGTH));
    }

    @Test
    @Timeout(30)
    void subscribe_whenResetFails_retryFailsWithNonRetryableExceptionCausedByResetFailure() {
        StallingResettableInputStream unresettable = new StallingResettableInputStream(DATA, -1, true);
        AsyncRequestBody body = AsyncRequestBody.fromInputStream(unresettable, CONTENT_LENGTH, executor);
        ByteRecordingSubscriber attempt1 = new ByteRecordingSubscriber();
        body.subscribe(attempt1);
        attempt1.awaitTermination();

        ByteRecordingSubscriber attempt2 = new ByteRecordingSubscriber();
        body.subscribe(attempt2);
        executor.openGate(1);
        attempt2.awaitTermination();

        assertThat(attempt2.error())
            .isInstanceOf(NonRetryableException.class)
            .hasMessage("Request cannot be retried, because the request stream could not be reset.")
            .hasCauseInstanceOf(IOException.class);
    }

    @Test
    @Timeout(30)
    void subscribe_whenStreamDoesNotSupportMarkAndPreviousWriterBlockedInRead_retryFailsWithoutWaitingForRead() {
        InputStream withoutMark = new FilterInputStream(stream) {
            @Override
            public boolean markSupported() {
                return false;
            }

            @Override
            public synchronized void reset() throws IOException {
                throw new IOException("mark/reset not supported");
            }
        };
        AsyncRequestBody body = AsyncRequestBody.fromInputStream(withoutMark, CONTENT_LENGTH, executor);
        body.subscribe(new ByteRecordingSubscriber());
        stream.awaitStalled();

        ByteRecordingSubscriber attempt2 = new ByteRecordingSubscriber();
        executor.openGate(1);
        body.subscribe(attempt2);
        attempt2.awaitTermination();

        assertThat(attempt2.error())
            .isInstanceOf(NonRetryableException.class)
            .hasMessage("Request cannot be retried, because the request stream could not be reset.")
            .hasCauseInstanceOf(IOException.class);
        assertThat(attempt2.bytes()).isEmpty();
    }

    @Test
    @Timeout(30)
    void subscribe_whenPreviousWriterNotInterruptedReadsAfterRetryReset_previousWriterReadsNothingMore() {
        useExecutor(AttemptGatedExecutor.nonInterrupting());
        AsyncRequestBody body = AsyncRequestBody.fromInputStream(new StallingResettableInputStream(DATA, -1), CONTENT_LENGTH,
                                                                 executor);
        CountDownLatch previousWriterHoldsFirstChunk = new CountDownLatch(1);
        CountDownLatch retryReadFirstChunk = new CountDownLatch(1);
        ByteRecordingSubscriber attempt1 = new ByteRecordingSubscriber(0, () -> {
            previousWriterHoldsFirstChunk.countDown();
            UninterruptibleLatches.await(retryReadFirstChunk, "the retry to read its first chunk");
        });
        ByteRecordingSubscriber attempt2 = new ByteRecordingSubscriber(0, () -> {
            retryReadFirstChunk.countDown();
            executor.awaitExited(0);
        });
        body.subscribe(attempt1);
        UninterruptibleLatches.await(previousWriterHoldsFirstChunk, "the previous writer to deliver its first chunk");

        body.subscribe(attempt2);
        attempt2.awaitTermination();

        assertThat(attempt1.ranges()).isEqualTo("[0, 16384)");
        assertThat(attempt2.summary()).isEqualTo(ByteRecordingSubscriber.completedSummary(0, (int) CONTENT_LENGTH));
    }

    @Test
    @Timeout(30)
    void subscribe_whenNewerAttemptSubscribesWhileRetryWaitsOnNonInterruptingExecutor_waitingRetryDoesNotReset() {
        useExecutor(AttemptGatedExecutor.nonInterrupting(2));
        AsyncRequestBody body = bodyWithResetWait(LONG_RESET_WAIT);
        body.subscribe(new ByteRecordingSubscriber());
        stream.awaitStalled();
        ByteRecordingSubscriber attempt2 = new ByteRecordingSubscriber();
        body.subscribe(attempt2);
        Thread attempt2Writer = executor.runner(1);
        awaitParkedOnLockOrExited(attempt2Writer, 1);
        ByteRecordingSubscriber attempt3 = new ByteRecordingSubscriber();
        body.subscribe(attempt3);

        // Released while attempt 2 is still parked on the lock, so it takes the lock without passing the wait loop's check.
        awaitParkedOnLockOrExited(attempt2Writer, 1);
        stream.release();
        executor.awaitExited(1);
        int resetsBeforeNewestAttemptRuns = stream.resetCount();
        executor.openGate(2);
        attempt3.awaitTermination();

        assertThat(resetsBeforeNewestAttemptRuns).isZero();
        assertThat(attempt2.bytes()).isEmpty();
        assertThat(attempt3.summary()).isEqualTo(ByteRecordingSubscriber.completedSummary(0, (int) CONTENT_LENGTH));
        assertThat(stream.resetCount()).isEqualTo(1);
    }

    /**
     * Waits until the thread is parked in a timed wait on a {@link ReentrantLock}, or the given attempt's writer has exited.
     */
    private void awaitParkedOnLockOrExited(Thread thread, int attempt) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(UninterruptibleLatches.AWAIT_SECONDS);
        while (!executor.hasExited(attempt)) {
            Object blocker = LockSupport.getBlocker(thread);
            if (thread.getState() == Thread.State.TIMED_WAITING && blocker != null
                && blocker.getClass().getName().startsWith(ReentrantLock.class.getName())) {
                return;
            }
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for writer " + attempt + " to wait for the lock");
            }
            Thread.yield();
        }
    }

    private void useExecutor(AttemptGatedExecutor replacement) {
        executor.shutdownNow();
        executor = replacement;
    }

    private AsyncRequestBody bodyWithResetWait(Duration resetWait) {
        return new InputStreamWithExecutorAsyncRequestBody(AsyncRequestBodyFromInputStreamConfiguration.builder()
                                                                                                       .inputStream(stream)
                                                                                                       .contentLength(CONTENT_LENGTH)
                                                                                                       .executor(executor)
                                                                                                       .build(),
                                                           resetWait);
    }

    private static byte[] offsetEncodedBytes(int length) {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        for (int offset = 0; offset < length; offset += Integer.BYTES) {
            buffer.putInt(offset);
        }
        return buffer.array();
    }
}
