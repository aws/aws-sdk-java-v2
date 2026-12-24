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

package software.amazon.awssdk.services.s3.internal.multipart.utils;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import software.amazon.awssdk.core.async.CloseableAsyncRequestBody;

/**
 * A Subscription for a fixed list of parts that delivers them from inside request(), on the calling thread. It counts each
 * part before handing it over, and signals onComplete from the request() call that finds every part counted. Such a
 * publisher relies on Reactive Streams rule 2.7: request() and cancel() calls must not overlap. This class records whether
 * calls from different threads ever did.
 *
 * <p>Tests hold threads in a given order with {@link #afterPartCounted} and {@link #afterPartDelivered}, which run on the
 * thread that counted or delivered the part.
 */
public final class RequestDeliveringSubscription implements Subscription {
    private final Subscriber<? super CloseableAsyncRequestBody> subscriber;
    private final List<CloseableAsyncRequestBody> parts;
    private final AtomicInteger partsCounted = new AtomicInteger();
    private final AtomicBoolean completeSignalled = new AtomicBoolean();
    private final Map<Thread, Integer> callDepthByThread = new ConcurrentHashMap<>();
    private final AtomicBoolean overlappingCalls = new AtomicBoolean();
    private final Map<Integer, Runnable> afterCounted = new ConcurrentHashMap<>();
    private final Map<Integer, Runnable> afterDelivered = new ConcurrentHashMap<>();
    private volatile boolean cancelled;

    public RequestDeliveringSubscription(Subscriber<? super CloseableAsyncRequestBody> subscriber,
                                         List<CloseableAsyncRequestBody> parts) {
        this.subscriber = subscriber;
        this.parts = parts;
    }

    /**
     * Runs the action after part {@code partNumber} (1-based) is counted, before it is handed to onNext.
     */
    public void afterPartCounted(int partNumber, Runnable action) {
        afterCounted.put(partNumber, action);
    }

    /**
     * Runs the action after onNext for part {@code partNumber} (1-based) returns.
     */
    public void afterPartDelivered(int partNumber, Runnable action) {
        afterDelivered.put(partNumber, action);
    }

    public boolean hadOverlappingCalls() {
        return overlappingCalls.get();
    }

    @Override
    public void request(long n) {
        enter();
        try {
            for (long i = 0; i < n && !cancelled; i++) {
                int previouslyCounted = partsCounted.getAndUpdate(c -> Math.min(c + 1, parts.size()));
                if (previouslyCounted == parts.size()) {
                    break;
                }
                int partNumber = previouslyCounted + 1;
                afterCounted.getOrDefault(partNumber, () -> { }).run();
                subscriber.onNext(parts.get(partNumber - 1));
                afterDelivered.getOrDefault(partNumber, () -> { }).run();
            }
            if (!cancelled && partsCounted.get() == parts.size() && completeSignalled.compareAndSet(false, true)) {
                subscriber.onComplete();
            }
        } finally {
            exit();
        }
    }

    @Override
    public void cancel() {
        enter();
        try {
            cancelled = true;
        } finally {
            exit();
        }
    }

    /**
     * Waits until {@code latch} is released or {@code thread} is blocked on a monitor, such as a lock that serializes calls
     * on this subscription.
     */
    public static void awaitLatchOrBlocked(CountDownLatch latch, Thread thread) {
        try {
            while (!latch.await(10, TimeUnit.MILLISECONDS)) {
                if (thread.getState() == Thread.State.BLOCKED) {
                    return;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * Waits up to five seconds for {@code latch} to be released.
     */
    public static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting for the other thread");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private void enter() {
        callDepthByThread.merge(Thread.currentThread(), 1, Integer::sum);
        if (callDepthByThread.size() > 1) {
            overlappingCalls.set(true);
        }
    }

    private void exit() {
        callDepthByThread.computeIfPresent(Thread.currentThread(), (thread, depth) -> depth == 1 ? null : depth - 1);
    }
}
