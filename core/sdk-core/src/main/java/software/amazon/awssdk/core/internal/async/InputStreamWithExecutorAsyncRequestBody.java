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

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.reactivestreams.Subscriber;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.SdkTestInternalApi;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.async.AsyncRequestBodyFromInputStreamConfiguration;
import software.amazon.awssdk.core.async.BlockingInputStreamAsyncRequestBody;
import software.amazon.awssdk.core.internal.async.RequestInputStreamSource.AttemptInputStream;
import software.amazon.awssdk.core.internal.util.NoopSubscription;
import software.amazon.awssdk.utils.IoUtils;
import software.amazon.awssdk.utils.Logger;
import software.amazon.awssdk.utils.ThreadFactoryBuilder;
import software.amazon.awssdk.utils.async.EventListeningSubscriber;

/**
 * A {@link AsyncRequestBody} that allows reading data off of an {@link InputStream} using a background
 * {@link ExecutorService}.
 * <p>
 * Created via {@link AsyncRequestBody#fromInputStream(InputStream, Long, ExecutorService)}.
 */
@SdkInternalApi
public class InputStreamWithExecutorAsyncRequestBody implements AsyncRequestBody {
    private static final Logger log = Logger.loggerFor(InputStreamWithExecutorAsyncRequestBody.class);
    private static final Duration RETRY_RESET_WAIT = Duration.ofSeconds(10);

    private final Object subscribeLock = new Object();
    private final RequestInputStreamSource streamSource;
    private final Long contentLength;
    private final ExecutorService executor;

    private Future<?> writeFuture;

    private static final class SharedExecutor {
        private static final ExecutorService INSTANCE = Executors.newCachedThreadPool(
            new ThreadFactoryBuilder().threadNamePrefix("sdk-async-input-stream").daemonThreads(true).build()
        );
    }

    public InputStreamWithExecutorAsyncRequestBody(AsyncRequestBodyFromInputStreamConfiguration configuration) {
        this(configuration, RETRY_RESET_WAIT);
    }

    @SdkTestInternalApi
    public InputStreamWithExecutorAsyncRequestBody(AsyncRequestBodyFromInputStreamConfiguration configuration,
                                                   Duration retryResetWait) {
        InputStream inputStream = configuration.inputStream();
        this.streamSource = new RequestInputStreamSource(inputStream, retryResetWait);
        this.contentLength = configuration.contentLength();
        this.executor = configuration.executor() != null
            ? configuration.executor()
            : SharedExecutor.INSTANCE;
        IoUtils.markStreamWithMaxReadLimit(inputStream, configuration.maxReadLimit());
    }

    @Override
    public Optional<Long> contentLength() {
        return Optional.ofNullable(contentLength);
    }

    @Override
    public void subscribe(Subscriber<? super ByteBuffer> s) {
        // Each subscribe cancels the previous subscribe.
        synchronized (subscribeLock) {
            try {
                AttemptInputStream attemptStream = streamSource.startAttempt();
                if (writeFuture != null) {
                    writeFuture.cancel(true);
                }

                BlockingInputStreamAsyncRequestBody delegate = AsyncRequestBody.forBlockingInputStream(contentLength);
                writeFuture = executor.submit(() -> doBlockingWrite(delegate, attemptStream));
                delegate.subscribe(onCancel(s, attemptStream::cancel));
            } catch (Throwable t) {
                s.onSubscribe(new NoopSubscription(s));
                s.onError(t);
            }
        }
    }

    @Override
    public String body() {
        return BodyType.STREAM.getName();
    }

    @SdkTestInternalApi
    public Future<?> activeWriteFuture() {
        synchronized (subscribeLock) {
            return writeFuture;
        }
    }

    private void doBlockingWrite(BlockingInputStreamAsyncRequestBody asyncRequestBody, InputStream attemptStream) {
        try {
            asyncRequestBody.writeInputStream(attemptStream);
        } catch (Throwable t) {
            log.debug(() -> "Encountered error while writing input stream to service.", t);
            throw t;
        }
    }

    private static <T> Subscriber<T> onCancel(Subscriber<T> subscriber, Runnable cancelListener) {
        return new EventListeningSubscriber<>(subscriber, null, null, cancelListener);
    }
}
