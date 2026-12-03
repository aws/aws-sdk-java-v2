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

package software.amazon.awssdk.s3.mockserver.server.wiremock;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.common.NetworkAddressRules;
import com.github.tomakehurst.wiremock.core.Options;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.stubbing.StubMapping;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.CapturedResponse;
import software.amazon.awssdk.s3.mockserver.server.MockResponder;
import software.amazon.awssdk.s3.mockserver.server.Request;
import software.amazon.awssdk.s3.mockserver.server.ResponderChain;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.server.ServedVersion;

public final class MockS3 implements S3Server {

    public static final String FAULT_PREFIX = "MockS3 fault: ";

    static final int CONTAINER_THREADS = 64;

    private static final int MAX_CAPTURE_BYTES = 1024 * 1024;
    private static final int HISTORY_BODY_PREFIX = 64 * 1024;
    private static final long IN_FLIGHT_POLL_MILLIS = 50;

    private final Path stateDir;
    private final WireMockServer server;
    private final StubMapping catchAll;
    private final ResponderChain responders = new ResponderChain();
    private final List<String> faults = new CopyOnWriteArrayList<>();

    private final Object exchangeSignal = new Object();
    private final List<MockExchange> exchanges = new ArrayList<>();
    private long ledgerVersion;

    private final Object historyLock = new Object();
    private final List<CapturedExchange> history = new ArrayList<>();
    private long historyEpoch;

    public MockS3() throws IOException {
        this.stateDir = Files.createTempDirectory("mockserver-mocks3-");
        WireMockServer created = null;
        try {
            WireMockConfiguration options = baseOptions(stateDir)
                    .extensions(new S3ResponderTransformer(responders, MAX_CAPTURE_BYTES, this),
                            new ResponseProgressRecorder(this));
            created = new WireMockServer(options);
            this.catchAll = startOnLoopback(created);
            JettyRequestListener.install(created, new Ledger());
        } catch (RuntimeException | Error e) {
            if (created != null) {
                created.stop();
            }
            try {
                deleteStateDir();
            } catch (UncheckedIOException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
        this.server = created;
    }

    static StubMapping startOnLoopback(WireMockServer server) {
        StubMapping catchAll = server.stubFor(any(anyUrl()).atPriority(Integer.MAX_VALUE)
                .willReturn(aResponse().withStatus(599).withHeader(S3ResponderTransformer.MARKER_HEADER, "1")));
        JettyConnectors.bindAll(server, S3Server.HOST);
        server.start();
        for (String host : JettyConnectors.hosts(server)) {
            if (!S3Server.HOST.equals(host)) {
                server.stop();
                throw new IllegalStateException("a WireMock connector listens on " + host + ", not on "
                        + S3Server.HOST + " alone");
            }
        }
        return catchAll;
    }

    static WireMockConfiguration baseOptions(Path stateDir) {
        return WireMockConfiguration.options()
                .dynamicPort()
                .bindAddress(S3Server.HOST)
                .enableBrowserProxying(true)
                .caKeystorePath(stateDir.resolve("ca-keystore.jks").toString())
                .usingFilesUnderDirectory(stateDir.toString())
                .disableRequestJournal()
                .gzipDisabled(true)
                .stubRequestLoggingDisabled(true)
                .adminAuthenticator(request -> false)
                .limitProxyTargets(NetworkAddressRules.builder().deny("*").deny("0.0.0.0-255.255.255.255").build())
                .useChunkedTransferEncoding(Options.ChunkedEncodingPolicy.ALWAYS)
                .containerThreads(CONTAINER_THREADS);
    }

    @Override
    public int port() {
        return server.port();
    }

    public StubMapping stubFor(MappingBuilder mapping) {
        StubMapping stub = mapping.build();
        if (stub.getResponse() != null && stub.getResponse().isProxyResponse()) {
            throw new IllegalArgumentException("a MockS3 stub may not proxy: " + stub.getResponse().getProxyBaseUrl());
        }
        server.addStubMapping(stub);
        return stub;
    }

    @Override
    public void enqueueResponse(Response response) {
        responders.add(MockResponder.once(response));
    }

    @Override
    public void enqueueResponder(MockResponder responder) {
        responders.add(responder);
    }

    @Override
    public void enqueueResponder(Predicate<Request> filter, BiFunction<Request, byte[], Response> producer) {
        responders.add(MockResponder.of(filter, producer));
    }

    @Override
    public List<String> unmatchedMockRequests() {
        List<String> all = new ArrayList<>(responders.unmatchedRequests());
        for (String fault : faults) {
            all.add(FAULT_PREFIX + fault);
        }
        return Collections.unmodifiableList(new ArrayList<>(all));
    }

    boolean catchAllRegistered() {
        return server.getStubMappings().stream().anyMatch(stub -> stub.getId().equals(catchAll.getId()));
    }

    void fault(String description) {
        faults.add(description);
    }

    void fault(MockExchange source, String description) {
        synchronized (historyLock) {
            if (source.epoch() != historyEpoch) {
                return;
            }
        }
        fault(description);
    }

    @Override
    public void clearPendingResponses() {
        responders.clearResponders();
        removeTestStubs();
    }

    @Override
    public List<ServedVersion> servedVersions() {
        return responders.servedVersions();
    }

    @Override
    public void reset() {
        clearExchanges();
        synchronized (historyLock) {
            history.clear();
            historyEpoch++;
        }
        responders.reset();
        faults.clear();
        removeTestStubs();
    }

    private void removeTestStubs() {
        for (StubMapping stub : server.getStubMappings()) {
            if (!stub.getId().equals(catchAll.getId())) {
                server.removeStub(stub);
            }
        }
    }

    @Override
    public List<CapturedExchange> takeExchanges() {
        List<MockExchange> drained = new ArrayList<>();
        synchronized (exchangeSignal) {
            exchanges.removeIf(live -> {
                if (!live.settled()) {
                    return false;
                }
                drained.add(live);
                return true;
            });
            ledgerVersion++;
            exchangeSignal.notifyAll();
        }
        return snapshotAll(drained);
    }

    @Override
    public List<CapturedRequest> takeRequests() {
        return takeExchanges().stream().map(CapturedExchange::request).collect(Collectors.toList());
    }

    @Override
    public List<CapturedExchange> exchanges() {
        return snapshotAll(live());
    }

    @Override
    public List<CapturedRequest> requests() {
        return exchanges().stream().map(CapturedExchange::request).collect(Collectors.toList());
    }

    @Override
    public int requestCount() {
        return exchangeCount(S3Server.Inclusion.REGISTERED);
    }

    @Override
    public int exchangeCount(S3Server.Inclusion inclusion) {
        synchronized (exchangeSignal) {
            return countLocked(inclusion);
        }
    }

    @Override
    public CapturedExchange exchangeMatching(Predicate<CapturedRequest> predicate) {
        List<CapturedExchange> matches = exchangesMatching(predicate);
        if (matches.size() != 1) {
            List<CapturedExchange> all = exchanges();
            throw new IllegalStateException("Expected exactly one matching request, found "
                    + matches.size() + " of " + all.size() + " recorded "
                    + all.stream().map(e -> e.state().name()).collect(Collectors.toList())
                    + (all.stream().anyMatch(CapturedExchange::inFlight)
                    ? " — at least one exchange is still in flight, so this may be traffic this test"
                    + " caused but has not waited for; see S3Server.Inclusion"
                    : ""));
        }
        return matches.get(0);
    }

    @Override
    public List<CapturedExchange> exchangesMatching(Predicate<CapturedRequest> predicate) {
        return live().stream()
                .filter(MockExchange::hasResponseHead)
                .map(MockExchange::snapshot)
                .filter(e -> predicate.test(e.request()))
                .collect(Collectors.toList());
    }

    @Override
    public List<CapturedRequest> requestsMatching(Predicate<CapturedRequest> predicate) {
        return requests().stream().filter(predicate).collect(Collectors.toList());
    }

    @Override
    public List<CapturedExchange> history() {
        List<CapturedExchange> copy;
        synchronized (historyLock) {
            copy = new ArrayList<>(history);
        }
        copy.sort(Comparator.comparingLong(CapturedExchange::startNanos));
        return copy;
    }

    @Override
    public void clearExchanges() {
        synchronized (exchangeSignal) {
            exchanges.clear();
            ledgerVersion++;
            exchangeSignal.notifyAll();
        }
    }

    @Override
    public int awaitExchangeCount(int target, S3Server.Inclusion inclusion, long timeoutMillis) {
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        synchronized (exchangeSignal) {
            while (countLocked(inclusion) < target) {
                long remainingMillis = (deadline - System.nanoTime()) / 1_000_000L;
                if (remainingMillis <= 0) {
                    break;
                }
                try {
                    exchangeSignal.wait(remainingMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return countLocked(inclusion);
        }
    }

    @Override
    public int awaitQuiescence(long idleMillis, long timeoutMillis) {
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        synchronized (exchangeSignal) {
            long lastChange = System.nanoTime();
            long lastVersion = ledgerVersion;
            while (true) {
                long now = System.nanoTime();
                if (ledgerVersion != lastVersion) {
                    lastVersion = ledgerVersion;
                    lastChange = now;
                }
                long idleSoFarMillis = (now - lastChange) / 1_000_000L;
                boolean anyInFlight = exchanges.stream().anyMatch(live -> !live.settled());
                boolean idleLongEnough = idleSoFarMillis >= idleMillis;
                long remainingDeadlineMillis = (deadline - now) / 1_000_000L;
                if ((idleLongEnough && !anyInFlight) || remainingDeadlineMillis <= 0) {
                    return countLocked(S3Server.Inclusion.SETTLED);
                }
                long nextCheckMillis = idleLongEnough ? IN_FLIGHT_POLL_MILLIS : idleMillis - idleSoFarMillis;
                try {
                    exchangeSignal.wait(Math.max(1, Math.min(nextCheckMillis, remainingDeadlineMillis)));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return countLocked(S3Server.Inclusion.SETTLED);
                }
            }
        }
    }

    @Override
    public void close() {
        try {
            server.stop();
        } finally {
            deleteStateDir();
        }
    }

    private void deleteStateDir() {
        try (Stream<Path> paths = Files.walk(stateDir)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) {
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("could not delete MockS3's state directory " + stateDir, e);
        }
    }

    private int countLocked(S3Server.Inclusion inclusion) {
        if (inclusion == S3Server.Inclusion.REGISTERED) {
            return exchanges.size();
        }
        return (int) exchanges.stream().filter(MockExchange::settled).count();
    }

    private List<MockExchange> live() {
        synchronized (exchangeSignal) {
            return new ArrayList<>(exchanges);
        }
    }

    private static List<CapturedExchange> snapshotAll(List<MockExchange> entries) {
        return entries.stream().map(MockExchange::snapshot).collect(Collectors.toList());
    }

    private void signalLedgerChange() {
        synchronized (exchangeSignal) {
            ledgerVersion++;
            exchangeSignal.notifyAll();
        }
    }

    private long currentEpoch() {
        synchronized (historyLock) {
            return historyEpoch;
        }
    }

    private void settled(MockExchange live) {
        String decodeFault = live.decodeFault();
        if (decodeFault != null && !live.decodedByTransformer()) {
            fault(live, "the aws-chunked body of " + live.describe() + " could not be decoded: " + decodeFault);
        }
        admitToHistory(live);
    }

    private void admitToHistory(MockExchange live) {
        CapturedExchange settled = trimmedForHistory(live.snapshot());
        synchronized (historyLock) {
            if (live.epoch() == historyEpoch) {
                history.add(settled);
            }
        }
    }

    private static CapturedExchange trimmedForHistory(CapturedExchange exchange) {
        CapturedRequest q = exchange.request();
        CapturedRequest request = !"PUT".equals(q.method()) ? q : new CapturedRequest(q.method(), q.path(),
                q.queryParameters(), q.headers(), head(q.rawBody()), head(q.decodedBody()), q.fullBodyLength(),
                q.fullBodyDigest(), q.trailingHeaders(), q.connectHost());
        CapturedResponse a = exchange.response();
        CapturedResponse response = a == null || !S3RequestFilters.getObject().test(q) ? a
                : new CapturedResponse(a.statusCode(), a.statusText(), a.headers(), head(a.body()), head(a.decodedBody()),
                        a.bodyTotalLength());
        return new CapturedExchange(request, response, null, null, exchange.startNanos(), exchange.endNanos(),
                exchange.state(), exchange.handedOverNanos());
    }

    private static byte[] head(byte[] body) {
        return body == null || body.length <= HISTORY_BODY_PREFIX ? body : Arrays.copyOf(body, HISTORY_BODY_PREFIX);
    }

    private final class Ledger implements JettyRequestListener.Events {
        @Override
        public Object begin(String method, String target, List<String[]> headers) {
            if (target.startsWith("/__admin")) {
                fault("a request reached WireMock's admin API: " + method + " " + target);
                return null;
            }
            MockExchange exchange = new MockExchange(method, target, headers, System.nanoTime(), currentEpoch(),
                    MAX_CAPTURE_BYTES, MockS3.this::signalLedgerChange, MockS3.this::settled);
            synchronized (exchangeSignal) {
                exchanges.add(exchange);
                ledgerVersion++;
                exchangeSignal.notifyAll();
            }
            return exchange;
        }

        @Override
        public void content(Object handle, ByteBuffer bytes) {
            ((MockExchange) handle).requestContent(bytes);
        }

        @Override
        public void requestEnded(Object handle) {
            ((MockExchange) handle).requestEnded();
        }

        @Override
        public void requestFailed(Object handle, Throwable failure) {
            ((MockExchange) handle).requestAborted();
        }

        @Override
        public void responseFailed(Object handle, Throwable failure) {
            ((MockExchange) handle).responseFailed();
        }

        @Override
        public void completed(Object handle) {
            MockExchange exchange = (MockExchange) handle;
            exchange.requestAborted();
            exchange.fail("Jetty completed the exchange before it settled");
        }
    }
}
