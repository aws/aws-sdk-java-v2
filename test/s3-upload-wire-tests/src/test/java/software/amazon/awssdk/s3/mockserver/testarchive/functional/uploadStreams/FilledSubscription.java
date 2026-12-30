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

package software.amazon.awssdk.s3.mockserver.testarchive.functional.uploadStreams;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

final class FilledSubscription implements Subscription {
    private static final int CHUNK = 256 * 1024;

    private final Subscriber<? super ByteBuffer> subscriber;
    private final long emitted;
    private final byte fill;
    private final AtomicLong demand = new AtomicLong();
    private final AtomicInteger draining = new AtomicInteger();
    private long sent;
    private volatile boolean done;

    FilledSubscription(Subscriber<? super ByteBuffer> subscriber, long emitted, byte fill) {
        this.subscriber = subscriber;
        this.emitted = emitted;
        this.fill = fill;
    }

    @Override
    public void request(long n) {
        if (n <= 0) {
            if (!done) {
                done = true;
                subscriber.onError(new IllegalArgumentException("request(" + n + "): demand must be positive"));
            }
            return;
        }
        demand.getAndUpdate(d -> d + n < 0 ? Long.MAX_VALUE : d + n);
        drain();
    }

    @Override
    public void cancel() {
        done = true;
    }

    private void drain() {
        if (draining.getAndIncrement() != 0) {
            return;
        }
        int missed = 1;
        do {
            while (!done && sent < emitted && demand.get() > 0) {
                int chunk = (int) Math.min(CHUNK, emitted - sent);
                byte[] buf = new byte[chunk];
                Arrays.fill(buf, fill);
                sent += chunk;
                demand.decrementAndGet();
                subscriber.onNext(ByteBuffer.wrap(buf));
            }
            if (!done && sent >= emitted) {
                done = true;
                subscriber.onComplete();
            }
            missed = draining.addAndGet(-missed);
        } while (missed != 0);
    }
}
