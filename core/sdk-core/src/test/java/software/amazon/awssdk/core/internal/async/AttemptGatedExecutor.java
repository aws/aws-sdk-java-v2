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

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RunnableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;
import software.amazon.awssdk.utils.ThreadFactoryBuilder;

/**
 * Runs each submitted writer task on its own daemon thread, and holds the tasks of the given attempts (0 is the first attempt)
 * until {@link #openGate(int)}. Cancelling a returned future interrupts the task's thread, as with a JDK executor, unless the
 * executor is created with {@link #nonInterrupting(int...)}.
 */
final class AttemptGatedExecutor extends AbstractExecutorService {
    private static final int TRACKED_ATTEMPTS = 3;

    private final ExecutorService threads = Executors.newCachedThreadPool(
        new ThreadFactoryBuilder().threadNamePrefix("test-writer").daemonThreads(true).build());
    private final boolean interruptOnCancel;
    private final AtomicInteger submissions = new AtomicInteger();
    private final List<CountDownLatch> gates;
    private final List<CountDownLatch> submitted = latches(1, 1, 1);
    private final List<CountDownLatch> started = latches(1, 1, 1);
    private final List<CountDownLatch> exited = latches(1, 1, 1);
    private final AtomicReferenceArray<Thread> runners = new AtomicReferenceArray<>(TRACKED_ATTEMPTS);

    private AttemptGatedExecutor(boolean interruptOnCancel, int... heldAttempts) {
        this.interruptOnCancel = interruptOnCancel;
        int[] gateCounts = new int[TRACKED_ATTEMPTS];
        for (int attempt : heldAttempts) {
            gateCounts[attempt] = 1;
        }
        this.gates = latches(gateCounts);
    }

    /**
     * Holds the first retry (attempt 1) until its gate opens.
     */
    AttemptGatedExecutor() {
        this(true, 1);
    }

    static AttemptGatedExecutor nonInterrupting(int... heldAttempts) {
        return new AttemptGatedExecutor(false, heldAttempts);
    }

    void openGate(int attempt) {
        gates.get(attempt).countDown();
    }

    void openAllGates() {
        gates.forEach(CountDownLatch::countDown);
    }

    void awaitSubmitted(int attempt) {
        UninterruptibleLatches.await(submitted.get(attempt), "writer " + attempt + " to be submitted");
    }

    void awaitStarted(int attempt) {
        UninterruptibleLatches.await(started.get(attempt), "writer " + attempt + " to start");
    }

    void awaitExited(int attempt) {
        UninterruptibleLatches.await(exited.get(attempt), "writer " + attempt + " to exit");
    }

    boolean hasExited(int attempt) {
        return exited.get(attempt).getCount() == 0;
    }

    /**
     * Returns the thread running the given attempt's writer task, once it has started.
     */
    Thread runner(int attempt) {
        awaitStarted(attempt);
        return runners.get(attempt);
    }

    @Override
    protected <T> RunnableFuture<T> newTaskFor(Runnable runnable, T value) {
        return new FutureTask<T>(runnable, value) {
            @Override
            public boolean cancel(boolean mayInterruptIfRunning) {
                return super.cancel(mayInterruptIfRunning && interruptOnCancel);
            }
        };
    }

    @Override
    public void execute(Runnable command) {
        int attempt = Math.min(submissions.getAndIncrement(), TRACKED_ATTEMPTS - 1);
        submitted.get(attempt).countDown();
        threads.execute(() -> {
            try {
                gates.get(attempt).await();
                runners.set(attempt, Thread.currentThread());
                started.get(attempt).countDown();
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

    private static List<CountDownLatch> latches(int... counts) {
        CountDownLatch[] latches = new CountDownLatch[counts.length];
        for (int i = 0; i < counts.length; i++) {
            latches[i] = new CountDownLatch(counts[i]);
        }
        return Arrays.asList(latches);
    }
}
