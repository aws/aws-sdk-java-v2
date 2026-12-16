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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A mark/reset stream over a byte array whose {@code reset()} does not wait for an in-flight {@code read()}. The first read
 * that starts at {@code stallOffset} blocks until {@link #release()}, ignoring interrupts, then reads from wherever the
 * position is at that moment. A negative {@code stallOffset} never stalls.
 */
final class StallingResettableInputStream extends InputStream {
    private final byte[] data;
    private final int stallOffset;
    private final boolean failReset;
    private final AtomicBoolean stallArmed = new AtomicBoolean(true);
    private final AtomicInteger resets = new AtomicInteger();
    private final CountDownLatch stalled = new CountDownLatch(1);
    private final CountDownLatch interruptedWhileStalled = new CountDownLatch(1);
    private final CountDownLatch released = new CountDownLatch(1);
    private volatile int position;
    private volatile int markPosition;

    StallingResettableInputStream(byte[] data, int stallOffset) {
        this(data, stallOffset, false);
    }

    StallingResettableInputStream(byte[] data, int stallOffset, boolean failReset) {
        this.data = data;
        this.stallOffset = stallOffset;
        this.failReset = failReset;
    }

    int resetCount() {
        return resets.get();
    }

    void awaitStalled() {
        UninterruptibleLatches.await(stalled, "the stream read to stall");
    }

    void awaitInterruptedWhileStalled() {
        UninterruptibleLatches.await(interruptedWhileStalled, "the stalled read to be interrupted");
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

    @Override
    public boolean markSupported() {
        return true;
    }

    @Override
    public void mark(int readLimit) {
        markPosition = position;
    }

    @Override
    public void reset() throws IOException {
        resets.incrementAndGet();
        if (failReset) {
            throw new IOException("Reset is not supported by this test stream.");
        }
        position = markPosition;
    }

    private void blockIgnoringInterrupts() {
        boolean interrupted = false;
        while (true) {
            try {
                released.await();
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
}
