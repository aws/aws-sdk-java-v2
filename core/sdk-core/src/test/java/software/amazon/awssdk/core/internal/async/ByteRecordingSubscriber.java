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

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

/**
 * Requests unbounded demand and records each chunk with the stream offset decoded from its first four bytes.
 */
final class ByteRecordingSubscriber implements Subscriber<ByteBuffer> {
    private final int hookChunkIndex;
    private final Runnable beforeHookChunkReturns;
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final List<int[]> chunks = Collections.synchronizedList(new ArrayList<>());
    private final CountDownLatch terminated = new CountDownLatch(1);
    private volatile Subscription subscription;
    private volatile Throwable error;

    ByteRecordingSubscriber() {
        this(-1, () -> { });
    }

    ByteRecordingSubscriber(int hookChunkIndex, Runnable beforeHookChunkReturns) {
        this.hookChunkIndex = hookChunkIndex;
        this.beforeHookChunkReturns = beforeHookChunkReturns;
    }

    static String completedSummary(int start, int end) {
        return "completed, ranges [" + start + ", " + end + ")";
    }

    @Override
    public void onSubscribe(Subscription s) {
        subscription = s;
        s.request(Long.MAX_VALUE);
    }

    @Override
    public void onNext(ByteBuffer buffer) {
        int chunkIndex;
        synchronized (bytes) {
            chunks.add(new int[] {buffer.getInt(buffer.position()), buffer.remaining()});
            chunkIndex = chunks.size() - 1;
            byte[] copy = new byte[buffer.remaining()];
            buffer.get(copy);
            bytes.write(copy, 0, copy.length);
        }
        if (chunkIndex == hookChunkIndex) {
            beforeHookChunkReturns.run();
        }
    }

    @Override
    public void onError(Throwable t) {
        error = t;
        terminated.countDown();
    }

    @Override
    public void onComplete() {
        terminated.countDown();
    }

    void cancel() {
        subscription.cancel();
    }

    void awaitTermination() {
        UninterruptibleLatches.await(terminated, "the subscriber to complete or fail");
    }

    byte[] bytes() {
        synchronized (bytes) {
            return bytes.toByteArray();
        }
    }

    Throwable error() {
        return error;
    }

    String summary() {
        String outcome = terminated.getCount() > 0 ? "not terminated"
                                                   : error == null ? "completed" : "failed (" + error + ")";
        return outcome + ", ranges " + ranges();
    }

    String ranges() {
        StringBuilder result = new StringBuilder();
        synchronized (bytes) {
            int rangeStart = -1;
            int rangeEnd = -1;
            for (int[] chunk : chunks) {
                if (chunk[0] != rangeEnd) {
                    appendRange(result, rangeStart, rangeEnd);
                    rangeStart = chunk[0];
                }
                rangeEnd = chunk[0] + chunk[1];
            }
            appendRange(result, rangeStart, rangeEnd);
        }
        return result.length() == 0 ? "(none)" : result.toString();
    }

    private static void appendRange(StringBuilder result, int start, int end) {
        if (start >= 0) {
            result.append(result.length() == 0 ? "" : " + ").append('[').append(start).append(", ").append(end).append(')');
        }
    }
}
