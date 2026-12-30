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
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.HttpClient;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;

final class ShortBodyPublisher implements AsyncRequestBody {

    private final byte[] data;
    private final long declaredLength;
    private final S3Server awaitHeadOn;
    private final long headWaitMillis;
    private final int headsBeforeCall;
    private final AtomicInteger subscriptions = new AtomicInteger();
    private final AtomicInteger emissionsWithoutHead = new AtomicInteger();

    private ShortBodyPublisher(byte[] data, S3Server awaitHeadOn, long headWaitMillis) {
        this.data = data;
        this.declaredLength = data.length + 1L;
        this.awaitHeadOn = awaitHeadOn;
        this.headWaitMillis = headWaitMillis;
        this.headsBeforeCall = awaitHeadOn == null ? 0 : awaitHeadOn.exchangeCount(S3Server.Inclusion.REGISTERED);
    }

    static ShortBodyPublisher forClient(ConfiguredClient c, S3Server server, byte[] data, long headWaitMillis) {
        boolean headFirst = c.value(HttpClientFeature.class) == HttpClient.Type.NETTY_NIO
                && !S3TestBase.mockTransportRun();
        return new ShortBodyPublisher(data, headFirst ? server : null, headWaitMillis);
    }

    boolean waitsForHead() {
        return awaitHeadOn != null;
    }

    int emissionsWithoutHead() {
        return emissionsWithoutHead.get();
    }

    @Override
    public Optional<Long> contentLength() {
        return Optional.of(declaredLength);
    }

    @Override
    public void subscribe(Subscriber<? super ByteBuffer> subscriber) {
        int headTarget = headsBeforeCall + subscriptions.incrementAndGet();
        AtomicBoolean requested = new AtomicBoolean();
        AtomicBoolean cancelled = new AtomicBoolean();
        Runnable emit = () -> {
            if (!cancelled.get()) {
                subscriber.onNext(ByteBuffer.wrap(data));
                subscriber.onComplete();
            }
        };
        subscriber.onSubscribe(new Subscription() {
            @Override
            public void request(long n) {
                if (n <= 0) {
                    if (cancelled.compareAndSet(false, true)) {
                        subscriber.onError(new IllegalArgumentException("request(" + n + "): demand must be positive"));
                    }
                    return;
                }
                if (!requested.compareAndSet(false, true)) {
                    return;
                }
                if (awaitHeadOn == null) {
                    emit.run();
                    return;
                }
                Thread emitter = new Thread(() -> {
                    boolean headSeen = false;
                    try {
                        headSeen = awaitHeadOn.awaitExchangeCount(headTarget, S3Server.Inclusion.REGISTERED,
                                headWaitMillis) >= headTarget;
                    } finally {
                        if (!headSeen) {
                            emissionsWithoutHead.incrementAndGet();
                        }
                        emit.run();
                    }
                }, "mockserver-short-body-emitter");
                emitter.setDaemon(true);
                emitter.start();
            }

            @Override
            public void cancel() {
                cancelled.set(true);
            }
        });
    }
}
