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

package software.amazon.awssdk.s3.mockserver.testarchive;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.utils.SdkAutoCloseable;

public final class RunClients implements BeforeEachCallback {

    private static final Logger LOG = LogManager.getLogger(RunClients.class);

    private static final ExtensionContext.Namespace NAMESPACE = ExtensionContext.Namespace.create(RunClients.class);

    private static final AtomicInteger CLOSER_THREADS = new AtomicInteger();

    private static final ExecutorService CLOSER = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "mockserver-row-client-closer-" + CLOSER_THREADS.incrementAndGet());
        t.setDaemon(true);
        return t;
    });

    private static final int[] PENDING = new int[1];

    private static final long RUN_END_WAIT_MILLIS = 60_000;

    private static final Map<String, Integer> CLOSING = new ConcurrentHashMap<>();

    private static final Queue<AssertionError> FAILED_CLOSES = new ConcurrentLinkedQueue<>();

    @Override
    public void beforeEach(ExtensionContext context) {
        S3TestBase test = (S3TestBase) context.getRequiredTestInstance();
        String row = context.getUniqueId();
        context.getRoot().getStore(NAMESPACE).getOrComputeIfAbsent(RunEnd.class);
        test.attachRunClients(context.getStore(NAMESPACE)
                .getOrComputeIfAbsent(Clients.class, k -> new Clients(row), Clients.class));
    }

    static boolean awaitClosed(long millis) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        synchronized (PENDING) {
            while (PENDING[0] > 0) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    return false;
                }
                TimeUnit.NANOSECONDS.timedWait(PENDING, left);
            }
            return true;
        }
    }

    static Set<String> stillClosing() {
        return new TreeSet<>(CLOSING.keySet());
    }

    static AssertionError runEndFailure(long millis) throws InterruptedException {
        List<String> problems = new ArrayList<>();
        if (!awaitClosed(millis)) {
            problems.add("rows' clients still closing " + millis + " ms after the run's last test: " + stillClosing());
        }
        List<AssertionError> failed = new ArrayList<>();
        for (AssertionError e = FAILED_CLOSES.poll(); e != null; e = FAILED_CLOSES.poll()) {
            failed.add(e);
            problems.add(e.getMessage());
        }
        if (problems.isEmpty()) {
            return null;
        }
        AssertionError failure = new AssertionError("closing the rows' clients did not succeed:\n  - "
                + String.join("\n  - ", problems));
        failed.forEach(failure::addSuppressed);
        return failure;
    }

    static void requeue(AssertionError failure) {
        if (failure != null) {
            FAILED_CLOSES.add(failure);
        }
    }

    public static final class RunEnd implements ExtensionContext.Store.CloseableResource {
        @Override
        public void close() throws InterruptedException {
            AssertionError failure = runEndFailure(RUN_END_WAIT_MILLIS);
            if (failure != null) {
                throw failure;
            }
        }
    }

    private static void doneClosing(String row) {
        CLOSING.computeIfPresent(row, (k, n) -> n == 1 ? null : n - 1);
        finished();
    }

    private static void finished() {
        synchronized (PENDING) {
            PENDING[0]--;
            PENDING.notifyAll();
        }
    }

    public static final class Clients implements ExtensionContext.Store.CloseableResource {
        private final String row;
        private final Queue<Object> clients = new ConcurrentLinkedQueue<>();
        private volatile boolean closeStarted;

        Clients(String row) {
            this.row = row;
        }

        void add(Object client) {
            clients.add(client);
            if (closeStarted) {
                close();
            }
        }

        int size() {
            return clients.size();
        }

        List<Object> held() {
            return new ArrayList<>(clients);
        }

        boolean closeStarted() {
            return closeStarted;
        }

        @Override
        public void close() {
            closeStarted = true;
            List<Object> toClose = new ArrayList<>();
            for (Object client = clients.poll(); client != null; client = clients.poll()) {
                toClose.add(client);
            }
            synchronized (PENDING) {
                PENDING[0]++;
            }
            CLOSING.merge(row, 1, Integer::sum);
            try {
                CLOSER.execute(() -> closeAll(toClose));
            } catch (RuntimeException e) {
                doneClosing(row);
                throw e;
            }
        }

        private void closeAll(List<Object> toClose) {
            try {
                for (Object client : toClose) {
                    try {
                        closeClient(client);
                    } catch (RuntimeException | LinkageError | AssertionError e) {
                        LOG.warn("closing a client of row {} failed", row, e);
                        AssertionError failed = new AssertionError("closing a client of row " + row + " failed: " + e);
                        failed.initCause(e);
                        FAILED_CLOSES.add(failed);
                    }
                }
            } finally {
                doneClosing(row);
            }
        }

        private static void closeClient(Object client) {
            if (client instanceof ConfiguredClient) {
                ConfiguredClient configured = (ConfiguredClient) client;
                if (configured.asyncClient() != null) {
                    configured.asyncClient().close();
                }
                configured.client().close();
            } else if (client instanceof SdkAutoCloseable) {
                ((SdkAutoCloseable) client).close();
            }
        }
    }
}
