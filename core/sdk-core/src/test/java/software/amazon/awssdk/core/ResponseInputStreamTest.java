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

package software.amazon.awssdk.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;
import software.amazon.awssdk.http.Abortable;
import software.amazon.awssdk.http.AbortableInputStream;

class ResponseInputStreamTest {

    InputStream stream;
    Abortable abortable;
    AbortableInputStream abortableInputStream;

    @BeforeEach
    public void setUp() throws Exception {
        stream = Mockito.mock(InputStream.class);
        abortable = Mockito.mock(Abortable.class);
        abortableInputStream = AbortableInputStream.create(stream, abortable);
    }

    @Test
    void abort_withAbortable_closesUnderlyingStream() throws IOException {
        ResponseInputStream<Object> responseInputStream = new ResponseInputStream<>(new Object(), abortableInputStream);

        responseInputStream.abort();

        verify(abortable).abort();
        verify(stream).close();
        assertThat(responseInputStream.hasTimeoutTask()).isTrue();
        assertThat(responseInputStream.timeoutTaskDoneOrCancelled()).isTrue();
    }

    @Test
    void failedClose_withinAbort_isIgnored() throws IOException {
        ResponseInputStream<Object> responseInputStream = new ResponseInputStream<>(new Object(), abortableInputStream);

        Mockito.doThrow(new IOException()).when(stream).close();
        assertThatCode(responseInputStream::abort).doesNotThrowAnyException();

        verify(abortable).abort();
        verify(stream).close();
        assertThat(responseInputStream.hasTimeoutTask()).isTrue();
        assertThat(responseInputStream.timeoutTaskDoneOrCancelled()).isTrue();
    }

    @Test
    void abort_whenAbortableThrows_closesUnderlyingStream() throws IOException {
        ResponseInputStream<Object> responseInputStream = new ResponseInputStream<>(new Object(), abortableInputStream);
        Mockito.doThrow(new IllegalStateException("abort failed")).when(abortable).abort();

        assertThatThrownBy(responseInputStream::abort)
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("abort failed");

        verify(stream).close();
    }

    @Test
    void abort_withoutAbortable_closesUnderlyingStream() throws IOException {
        ResponseInputStream<Object> responseInputStream = new ResponseInputStream<>(new Object(), stream);

        responseInputStream.abort();

        verify(stream).close();
        assertThat(responseInputStream.hasTimeoutTask()).isTrue();
        assertThat(responseInputStream.timeoutTaskDoneOrCancelled()).isTrue();
    }

    @Test
    void close_withAbortable_closesUnderlyingStream() throws IOException {
        ResponseInputStream<Object> responseInputStream = new ResponseInputStream<>(new Object(), abortableInputStream);

        responseInputStream.close();

        verify(abortable, never()).abort();
        verify(stream).close();
        assertThat(responseInputStream.hasTimeoutTask()).isTrue();
        assertThat(responseInputStream.timeoutTaskDoneOrCancelled()).isFalse();
    }

    @Test
    void customTimeout_noRead_abortsAfterTimeout() throws Exception {
        ResponseInputStream<Object> responseInputStream = responseInputStream(Duration.ofSeconds(1));
        Thread.sleep(2000);

        verify(abortable).abort();
        verify(stream).close();
        assertThat(responseInputStream.hasTimeoutTask()).isTrue();
        assertThat(responseInputStream.timeoutTaskDoneOrCancelled()).isTrue();
    }

    @Test
    void customTimouet_readBeforeTimeout_cancelsTimeout() throws Exception {
        ResponseInputStream<Object> responseInputStream = responseInputStream(Duration.ofSeconds(1));
        responseInputStream.read();
        Thread.sleep(2000);

        verify(abortable, never()).abort();
        verify(stream).read();
        assertThat(responseInputStream.hasTimeoutTask()).isTrue();
        assertThat(responseInputStream.timeoutTaskDoneOrCancelled()).isTrue();
    }

    @Test
    void zeroTimeout_disablesTimeout() throws Exception {
        ResponseInputStream<Object> responseInputStream = responseInputStream(Duration.ZERO);
        Thread.sleep(2000);

        verify(abortable, never()).abort();
        verify(stream, never()).close();
        assertThat(responseInputStream.hasTimeoutTask()).isFalse();
    }

    @Test
    void negativeTimeout_disablesTimeout() throws Exception {
        ResponseInputStream<Object> responseInputStream = responseInputStream(Duration.ofSeconds(-1));
        Thread.sleep(2000);

        verify(abortable, never()).abort();
        verify(stream, never()).close();
        assertThat(responseInputStream.hasTimeoutTask()).isFalse();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("readMethods")
    void read_timeoutTaskRunsAfterFirstRead_doesNotAbort(String name, ReadMethod readMethod) throws IOException {
        AtomicReference<Runnable> timeoutTask = new AtomicReference<>();
        ResponseInputStream<Object> responseInputStream = responseInputStream(capturingScheduler(timeoutTask));

        readMethod.read(responseInputStream);
        timeoutTask.get().run();
        readMethod.read(responseInputStream);

        verify(abortable, never()).abort();
        verify(stream, never()).close();
    }

    @Test
    @Timeout(10)
    void read_timeoutTaskRunningDuringFirstRead_doesNotAbort() throws Exception {
        EntryHoldingScheduler scheduler = new EntryHoldingScheduler();
        try {
            ResponseInputStream<Object> responseInputStream =
                new ResponseInputStream<>(new Object(), abortableInputStream, Duration.ofMillis(1), scheduler);
            scheduler.taskStarted.await();

            responseInputStream.read();
            scheduler.releaseTask.countDown();
            scheduler.taskFinished.await();

            verify(stream).read();
            verify(abortable, never()).abort();
            verify(stream, never()).close();
        } finally {
            scheduler.shutdownNow();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("readMethods")
    void read_afterTimeout_throwsTimeoutException(String name, ReadMethod readMethod) throws IOException {
        AtomicReference<Runnable> timeoutTask = new AtomicReference<>();
        ResponseInputStream<Object> responseInputStream = responseInputStream(capturingScheduler(timeoutTask));

        timeoutTask.get().run();

        verify(abortable).abort();
        verify(stream).close();
        assertThatThrownBy(() -> readMethod.read(responseInputStream))
            .isInstanceOf(IOException.class)
            .hasMessageContaining("not read within the first-read timeout of [1000] milliseconds");
        verifyUnderlyingStreamNotRead();
    }

    @Test
    @Timeout(10)
    void read_duringTimeoutAbort_throwsTimeoutExceptionWithoutReadingUnderlyingStream() throws Exception {
        CountDownLatch abortStarted = new CountDownLatch(1);
        CountDownLatch releaseAbort = new CountDownLatch(1);
        doAnswer(i -> {
            abortStarted.countDown();
            releaseAbort.await();
            return null;
        }).when(abortable).abort();
        AtomicReference<Runnable> timeoutTask = new AtomicReference<>();
        ResponseInputStream<Object> responseInputStream = responseInputStream(capturingScheduler(timeoutTask));
        Thread timeoutThread = new Thread(timeoutTask.get());
        timeoutThread.start();
        abortStarted.await();

        assertThatThrownBy(responseInputStream::read).hasMessageContaining("first-read timeout");
        releaseAbort.countDown();
        timeoutThread.join();

        verifyUnderlyingStreamNotRead();
        verify(stream).close();
    }

    @Test
    void read_afterExplicitAbortBeforeFirstRead_delegatesToUnderlyingStream() throws IOException {
        AtomicReference<Runnable> timeoutTask = new AtomicReference<>();
        ResponseInputStream<Object> responseInputStream = responseInputStream(capturingScheduler(timeoutTask));

        responseInputStream.abort();
        responseInputStream.read();
        timeoutTask.get().run();

        verify(abortable).abort();
        verify(stream).read();
    }

    private void verifyUnderlyingStreamNotRead() throws IOException {
        verify(stream, never()).read();
        verify(stream, never()).read(any(byte[].class));
        verify(stream, never()).read(any(byte[].class), anyInt(), anyInt());
    }

    private static Stream<Arguments> readMethods() {
        return Stream.of(Arguments.of("read()", (ReadMethod) InputStream::read),
                         Arguments.of("read(byte[])", (ReadMethod) s -> s.read(new byte[8])),
                         Arguments.of("read(byte[], int, int)", (ReadMethod) s -> s.read(new byte[8], 0, 8)));
    }

    /**
     * Returns a scheduler that records the timeout task instead of running it. The returned future's {@code cancel} has no
     * effect, so the test controls when, and whether, the task runs.
     */
    private static ScheduledExecutorService capturingScheduler(AtomicReference<Runnable> task) {
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        ScheduledFuture<?> future = mock(ScheduledFuture.class);
        doAnswer(i -> {
            task.set(i.getArgument(0));
            return future;
        }).when(scheduler).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
        return scheduler;
    }

    private ResponseInputStream<Object> responseInputStream(ScheduledExecutorService scheduler) {
        return new ResponseInputStream<>(new Object(), abortableInputStream, Duration.ofSeconds(1), scheduler);
    }

    private ResponseInputStream<Object> responseInputStream(Duration timeout) {
        return new ResponseInputStream<>(new Object(), abortableInputStream, timeout);
    }

    private interface ReadMethod {
        int read(InputStream stream) throws IOException;
    }

    /**
     * Holds each scheduled task on the scheduler thread before it runs, so the test can act while the task is running.
     */
    private static final class EntryHoldingScheduler extends ScheduledThreadPoolExecutor {
        private final CountDownLatch taskStarted = new CountDownLatch(1);
        private final CountDownLatch releaseTask = new CountDownLatch(1);
        private final CountDownLatch taskFinished = new CountDownLatch(1);

        private EntryHoldingScheduler() {
            super(1);
        }

        @Override
        public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            return super.schedule(() -> {
                taskStarted.countDown();
                try {
                    releaseTask.await();
                    command.run();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    taskFinished.countDown();
                }
            }, delay, unit);
        }
    }
}
