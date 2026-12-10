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

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.core.exception.NonRetryableException;

/**
 * The caller's input stream, shared by every attempt of one request. Each attempt reads it through its own
 * {@link AttemptInputStream}.
 * <p>
 * Only one attempt uses the stream at a time. Once a retry starts, reads by earlier attempts fail without touching the stream,
 * so they cannot read bytes the retry needs to send. Before its first read, the retry waits for any read still in progress
 * from an earlier attempt to return, then resets the stream to its mark.
 */
@SdkInternalApi
final class RequestInputStreamSource {
    /**
     * The longest single {@code tryLock} while a retry waits to reset the stream. Between these waits, the retry checks whether
     * a newer attempt has started or its subscription was cancelled.
     */
    private static final long MAX_WAIT_SLICE_NANOS = TimeUnit.MILLISECONDS.toNanos(100);

    private final InputStream stream;
    private final Duration resetWait;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile int currentAttempt;

    RequestInputStreamSource(InputStream stream, Duration resetWait) {
        this.stream = stream;
        this.resetWait = resetWait;
    }

    /**
     * Starts a new attempt, so every earlier attempt is superseded. Callers must not call this concurrently.
     */
    AttemptInputStream startAttempt() {
        int attempt = currentAttempt + 1;
        currentAttempt = attempt;
        return new AttemptInputStream(attempt);
    }

    /**
     * One attempt's view of the shared stream. Closing it does not close the shared stream.
     */
    final class AttemptInputStream extends InputStream {
        private final int attempt;
        private volatile boolean subscriptionCancelled;

        /**
         * True for a retry until it has reset the shared stream to its mark. A retry must reset the stream before its first
         * read, so that it sends the stream from the start. The first attempt is already at the mark and never resets.
         */
        private volatile boolean resetPending;

        private AttemptInputStream(int attempt) {
            this.attempt = attempt;
            this.resetPending = attempt > 1;
        }

        void cancel() {
            subscriptionCancelled = true;
        }

        @Override
        public int read() throws IOException {
            byte[] single = new byte[1];
            int read = read(single, 0, 1);
            return read == -1 ? -1 : single[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            resetIfPending();
            lockAsCurrentAttempt();
            try {
                return stream.read(b, off, len);
            } finally {
                lock.unlock();
            }
        }

        @Override
        public long skip(long n) throws IOException {
            resetIfPending();
            lockAsCurrentAttempt();
            try {
                return stream.skip(n);
            } finally {
                lock.unlock();
            }
        }

        /**
         * Returns 0 while a reset is pending, so sizing a read buffer never waits for an earlier attempt.
         */
        @Override
        public int available() throws IOException {
            if (resetPending) {
                return 0;
            }
            lockAsCurrentAttempt();
            try {
                return stream.available();
            } finally {
                lock.unlock();
            }
        }

        /**
         * Locks the shared stream for one access by this attempt, or throws {@link CancellationException} without the lock if a
         * newer attempt has started. If the thread is interrupted while waiting, a superseded attempt gives up at once, and the
         * current attempt keeps waiting, because reads of the caller's stream have never been interruptible.
         */
        private void lockAsCurrentAttempt() {
            try {
                lock.lockInterruptibly();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throwIfSuperseded();
                lock.lock();
            }
            // Check only while holding the lock. A check before locking leaves a gap in which a retry can start and reset the
            // stream, and this attempt would then read the bytes the retry needs to send.
            try {
                throwIfSuperseded();
            } catch (RuntimeException e) {
                lock.unlock();
                throw e;
            }
        }

        private void throwIfSuperseded() {
            if (attempt != currentAttempt) {
                throw new CancellationException("A newer attempt of this request is using the request input stream.");
            }
        }

        /**
         * On a retry's first access, resets the shared stream to its mark. If an earlier attempt is still inside a read, this
         * first waits, up to the reset wait, for that read to return, because a reset during a read moves the position under it.
         * It stops waiting if a newer attempt starts or this attempt's subscription is cancelled. If the wait or the reset
         * fails, the reset stays pending, so this attempt never reads from a position it did not reset to.
         */
        private void resetIfPending() {
            if (!resetPending) {
                return;
            }
            if (!stream.markSupported()) {
                // The reset cannot succeed, so fail at once, as before, rather than wait for an earlier attempt's read.
                throw cannotReset(new IOException("mark/reset not supported"));
            }
            long deadline = System.nanoTime() + resetWait.toNanos();
            boolean locked = false;
            try {
                while (!locked) {
                    throwIfSupersededOrCancelled();
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) {
                        throw resetWaitTimedOut();
                    }
                    locked = lock.tryLock(Math.min(remaining, MAX_WAIT_SLICE_NANOS), TimeUnit.NANOSECONDS);
                }
                throwIfSupersededOrCancelled();
                resetStream();
                resetPending = false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throwIfSupersededOrCancelled();
                throw new CancellationException("Interrupted while waiting to reset the request input stream for a retry.");
            } finally {
                if (locked) {
                    lock.unlock();
                }
            }
        }

        private void throwIfSupersededOrCancelled() {
            throwIfSuperseded();
            if (subscriptionCancelled) {
                throw new CancellationException("The request body subscription was cancelled before the request input stream "
                                                + "could be reset for a retry.");
            }
        }

        private void resetStream() {
            try {
                stream.reset();
            } catch (IOException e) {
                throw cannotReset(e);
            }
        }

        private NonRetryableException cannotReset(IOException cause) {
            return NonRetryableException.create("Request cannot be retried, because the request stream could not be reset.",
                                                cause);
        }

        private NonRetryableException resetWaitTimedOut() {
            return NonRetryableException.create(
                "Request cannot be retried, because a read of the request input stream by the previous attempt did not return "
                + "within " + describe(resetWait) + ", so the stream could not be reset safely. Use an input stream whose "
                + "read() does not block indefinitely, or use AsyncRequestBody.fromFile or AsyncRequestBody.fromBytes when the "
                + "data is already on disk or in memory.");
        }
    }

    private static String describe(Duration duration) {
        long millis = duration.toMillis();
        return millis % 1000 == 0 ? millis / 1000 + " seconds" : millis + " milliseconds";
    }
}
