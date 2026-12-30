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


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.fail;
import static org.assertj.core.api.InstanceOfAssertFactories.type;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;
import java.util.function.LongPredicate;
import java.util.stream.Collectors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.opentest4j.TestAbortedException;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.s3.mockserver.client.ClientBuilder;
import software.amazon.awssdk.s3.mockserver.client.ClientBuilds;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ClientSuccessOrFailure;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.HttpClient;
import software.amazon.awssdk.s3.mockserver.client.KnownRefusal;
import software.amazon.awssdk.s3.mockserver.client.MockTransport;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.SyncOverAsync;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature;
import software.amazon.awssdk.s3.mockserver.invariants.Destination;
import software.amazon.awssdk.s3.mockserver.invariants.Invariant;
import software.amazon.awssdk.s3.mockserver.invariants.Observation;
import software.amazon.awssdk.s3.mockserver.invariants.ObservationSink;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.server.helpers.AccessPoint;
import software.amazon.awssdk.s3.mockserver.server.helpers.AccessPointRegistry;
import software.amazon.awssdk.s3.mockserver.server.helpers.MultiRegionAccessPoint;
import software.amazon.awssdk.s3.mockserver.server.helpers.S3Host;
import software.amazon.awssdk.s3.mockserver.server.helpers.sigv4a.SigV4aVerifier;
import software.amazon.awssdk.s3.mockserver.server.invariants.DestinationCheck;
import software.amazon.awssdk.s3.mockserver.server.invariants.WireInvariants;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.MockBucket;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.utils.SdkAutoCloseable;

@ExtendWith({ MockServerLifecycle.class, RunClients.class, WireChecks.class })
public abstract class S3TestBase {

    private static final Logger LOG = LogManager.getLogger(S3TestBase.class);

    private static final int NO_PORT = -1;

    private static final int PROVOCATION_NETTY_EVENT_LOOPS = 64;

    private static final String SDK_THREAD_PREFIX = "sdk-";

    private static final long CLIENT_THREAD_END_MILLIS = 10_000;

    private static final AwsCredentialsProvider DUMMY_CREDS = StaticCredentialsProvider.create(
            AwsBasicCredentials.create("AROA123456789EXAMPLE",
                    "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY"));

    private static final String MOCK_ACCESS_POINT_NAME = "sdk-testing-ap";

    private static final String MOCK_ACCESS_POINT_ALIAS =
            MOCK_ACCESS_POINT_NAME + "-0000000000000000000000000000000000" + S3Host.ALIAS_SUFFIX;

    private static final String MOCK_MRAP_NAME = "sdk-testing-mrap";

    private static final String MOCK_MRAP_ALIAS = "mock000000000" + MultiRegionAccessPoint.ALIAS_SUFFIX;

    private static final String MOCK_FSX_ONTAP_NAME = "sdk-testing-fsx-ontap";

    private static final String MOCK_FSX_ONTAP_ALIAS =
            "sdk-fsx-ontap-0000000000000000000000000000000000" + S3Host.EXTERNAL_ALIAS_SUFFIX;

    private static final String MOCK_FSX_OPENZFS_NAME = "sdk-testing-fsx-openzfs";

    private static final String MOCK_FSX_OPENZFS_ALIAS =
            "sdk-fsx-openzfs-0000000000000000000000000000000000" + S3Host.EXTERNAL_ALIAS_SUFFIX;

    private static final long LATE_REQUEST_TIMEOUT_MILLIS = 5_000;

    private static final long SETTLE_IDLE_MILLIS = 1_000;
    private static final long SETTLE_TIMEOUT_MILLIS = 15_000;

    private S3Server server;

    private ObservationSink sink;

    private Map<String, Object> declaredBeforeIterations = Collections.emptyMap();

    private RunClients.Clients runClients;

    private Iteration iteration;

    private static final class Iteration {
        private final List<SdkAutoCloseable> clients = new java.util.concurrent.CopyOnWriteArrayList<>();
        private final CallerFutures futures = new CallerFutures();
    }

    private final Map<Invariant, List<Pin>> expectedViolations = new EnumMap<>(Invariant.class);

    private static final class Pin {
        private final String finding;
        private final String detailMarker;

        private Pin(String finding, String detailMarker) {
            this.finding = finding;
            this.detailMarker = detailMarker;
        }

        public String finding() {
            return finding;
        }

        public String detailMarker() {
            return detailMarker;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            Pin that = (Pin) o;
            return Objects.equals(finding, that.finding)
                    && Objects.equals(detailMarker, that.detailMarker);
        }

        @Override
        public int hashCode() {
            int result = Objects.hashCode(finding);
            result = 31 * result + Objects.hashCode(detailMarker);
            return result;
        }

        @Override
        public String toString() {
            return "Pin[finding=" + finding + ", detailMarker=" + detailMarker + "]";
        }
    }

    void attachRunClients(RunClients.Clients clients) {
        this.runClients = clients;
    }

    RunClients.Clients runClients() {
        return runClients;
    }

    void attachMockServer(S3Server attached) {
        this.server = attached;
    }

    void attachSink(ObservationSink opened) {
        this.sink = opened;
        S3Server mine = server;
        opened.destinationCheck(destination ->
                DestinationCheck.check(destination, mine.servedVersions(), mine.history(), opened));
    }

    protected final void expectInvariantViolation(Invariant invariant, String finding, String detailMarker) {
        if (!isProvocationRow()) {
            throw new IllegalStateException(getClass().getName()
                    + " may not pin an invariant: only classes in the testarchive.concurrency.provocation package may");
        }
        expectedViolations.computeIfAbsent(invariant, i -> new java.util.ArrayList<>()).add(new Pin(finding, detailMarker));
    }

    protected String bucket() {
        return MockBucket.NAME;
    }

    protected String versionedBucket() {
        return MockBucket.VERSIONED_NAME;
    }

    protected Region region() {
        return MockBucket.REGION;
    }

    protected ResolvedTarget target(S3Target target) {
        Objects.requireNonNull(target, "target");
        switch (target.kind()) {
            case S3_ACCESS_POINT:
                return ResolvedTarget.of(target, AccessPoint.of(MOCK_ACCESS_POINT_NAME,
                        MockBucket.ACCOUNT_ID, region().id(), MOCK_ACCESS_POINT_ALIAS, bucket()));
            case MULTI_REGION_ACCESS_POINT:
                return ResolvedTarget.of(target, MultiRegionAccessPoint.of(MOCK_MRAP_NAME, MockBucket.ACCOUNT_ID,
                        MOCK_MRAP_ALIAS, Collections.singletonMap(region().id(), bucket())));
            case FSX_ONTAP:
                return ResolvedTarget.of(target, AccessPoint.of(MOCK_FSX_ONTAP_NAME,
                        MockBucket.ACCOUNT_ID, region().id(), MOCK_FSX_ONTAP_ALIAS, bucket()));
            case FSX_OPENZFS:
                return ResolvedTarget.of(target, AccessPoint.of(MOCK_FSX_OPENZFS_NAME,
                        MockBucket.ACCOUNT_ID, region().id(), MOCK_FSX_OPENZFS_ALIAS, bucket()));
            default:
                throw new IllegalArgumentException("no MOCK access point for a target of kind " + target.kind());
        }
    }

    protected final AccessPointRegistry accessPoints() {
        return accessPoints(S3Target.Kind.S3_ACCESS_POINT);
    }

    protected final AccessPointRegistry accessPoints(S3Target.Kind kind) {
        Objects.requireNonNull(kind, "kind");
        if (kind == S3Target.Kind.MULTI_REGION_ACCESS_POINT) {
            throw new IllegalArgumentException("a Multi-Region Access Point is registered through "
                    + "accessPointsWithMultiRegion(), not accessPoints(kind)");
        }
        java.util.Set<AccessPoint> accessPoints = new java.util.LinkedHashSet<>();
        for (S3Target target : S3Target.ofKind(kind)) {
            accessPoints.add(target(target).accessPoint());
        }
        return AccessPointRegistry.of(accessPoints.toArray(new AccessPoint[0]));
    }

    protected final AccessPointRegistry accessPointsWithMultiRegion() {
        java.util.Set<MultiRegionAccessPoint> multiRegion = new java.util.LinkedHashSet<>();
        for (S3Target target : S3Target.ofKind(S3Target.Kind.MULTI_REGION_ACCESS_POINT)) {
            multiRegion.add(target(target).multiRegionAccessPoint());
        }
        return accessPoints().withMultiRegionAccessPoints(SigV4aVerifier.of(credentials()),
                multiRegion.toArray(new MultiRegionAccessPoint[0]));
    }

    protected Function<HttpClient.Type, SdkHttpClient.Builder<?>> syncTransport() {
        return null;
    }

    protected List<CapturedExchange> wireHistory() {
        return server.history();
    }

    void resetMockServer() {
        java.util.List<CapturedExchange> leftover;
        java.util.List<String> unmatchedMock;
        ObservationSink checked;
        try {
            try {
                leftover = server.exchanges();
                unmatchedMock = server.unmatchedMockRequests();
            } finally {
                checked = checkInvariants();
            }
        } finally {
            server.reset();
        }
        List<Observation> observed = checked == null ? Collections.emptyList() : checked.observations();
        Map<Invariant, Long> checkCounts = checked == null ? Collections.emptyMap() : checked.checkCounts();
        List<Observation> invariants = observed.stream().filter(o -> !pinned(o)).collect(Collectors.toList());
        List<String> unmetExpectations = new java.util.ArrayList<>();
        List<String> uncheckedPins = new java.util.ArrayList<>();
        expectedViolations.forEach((invariant, pins) -> {
            if (checkCounts.getOrDefault(invariant, 0L) == 0) {
                uncheckedPins.add(invariant.label() + " is pinned ("
                        + String.join(", ", pins.stream().map(Pin::finding).distinct().collect(Collectors.toList()))
                        + ") but was not checked");
                return;
            }
            pins.stream().filter(pin -> observed.stream().noneMatch(o -> o.invariant() == invariant && matches(pin, o)))
                    .forEach(pin -> unmetExpectations.add(invariant.label() + " was expected not to hold for \""
                            + pin.detailMarker() + "\", pinning " + pin.finding() + ", and it held"));
        });
        observed.stream().filter(this::pinned).forEach(o -> LOG.info("runtime-checks pinned: {}", o));
        expectedViolations.clear();
        List<String> unrun = checked == null ? Collections.emptyList() : checked.harnessErrors();
        IllegalStateException harness = null;
        try {
            assertLedgerAccountedFor(leftover, unmatchedMock);
        } catch (IllegalStateException ledger) {
            harness = ledger;
        }
        if (!unrun.isEmpty() || !uncheckedPins.isEmpty()) {
            List<String> problems = new java.util.ArrayList<>(unrun);
            problems.addAll(uncheckedPins);
            IllegalStateException checks = new IllegalStateException("a runtime check could not run: " + problems);
            if (harness == null) {
                harness = checks;
            } else {
                harness.addSuppressed(checks);
            }
        }
        if (harness != null) {
            if (!invariants.isEmpty()) {
                harness.addSuppressed(new AssertionError(describe(invariants)));
            }
            if (!unmetExpectations.isEmpty()) {
                harness.addSuppressed(new AssertionError(String.join("\n", unmetExpectations)));
            }
            throw harness;
        }
        if (!invariants.isEmpty() || !unmetExpectations.isEmpty()) {
            StringBuilder message = new StringBuilder();
            if (!invariants.isEmpty()) {
                message.append(describe(invariants));
            }
            unmetExpectations.forEach(u -> message.append(message.length() == 0 ? "" : "\n").append(u));
            fail(message.toString());
        }
    }

    private ObservationSink checkInvariants() {
        ObservationSink mine = sink;
        if (mine == null) {
            return null;
        }
        try {
            List<CapturedExchange> history = null;
            try {
                history = wireHistory();
                WireInvariants.check(history, mine.sources(), mine);
            } catch (RuntimeException e) {
                mine.harnessError("the wire checks failed: " + e);
            }
            for (Destination destination : history == null ? Collections.<Destination>emptyList() : mine.destinations()) {
                try {
                    DestinationCheck.check(destination, server.servedVersions(), history, mine);
                } catch (RuntimeException e) {
                    mine.harnessError(destination.path() + " could not be judged: " + e);
                }
            }
        } finally {
            mine.close();
            sink = null;
        }
        LOG.info("runtime-checks {} | checked {} | observed {}", mine.owner(), mine.checkCounts(),
                mine.observations().size());
        return mine;
    }

    private boolean pinned(Observation o) {
        return expectedViolations.getOrDefault(o.invariant(), Collections.emptyList()).stream().anyMatch(pin -> matches(pin, o));
    }

    private static boolean matches(Pin pin, Observation o) {
        return o.detail() != null && o.detail().contains(pin.detailMarker());
    }

    private static String describe(List<Observation> observed) {
        StringBuilder message = new StringBuilder(observed.size()
                + " runtime invariant(s) did not hold:");
        observed.forEach(o -> message.append("\n  - ").append(o));
        return message.toString();
    }

    private static void assertLedgerAccountedFor(List<CapturedExchange> leftover, List<String> unmatchedMock) {
        if (!unmatchedMock.isEmpty()) {
            throw new IllegalStateException(unmatchedMock.size()
                    + " MOCK request(s) had no matching mock response (answered 501 on MockS3, 500 in memory) — the test"
                    + " did not program a response for them: " + unmatchedMock);
        }
        if (!leftover.isEmpty()) {
            long inFlight = leftover.stream().filter(CapturedExchange::inFlight).count();
            throw new IllegalStateException(leftover.size()
                    + " request(s) were recorded but not asserted via assertTotalRequests"
                    + " (unaccounted/leaked traffic): "
                    + (leftover.size() - inFlight) + " settled, " + inFlight + " still in flight "
                    + leftover.stream().map(e -> e.request().method() + " " + e.request().path()
                            + " " + e.state()).collect(Collectors.toList())
                    + (inFlight > 0
                    ? ". A test that deliberately abandons a response must still clear the ledger with"
                    + " its terminal assertion (assertTotalRequests / assertSettledRequestCount) —"
                    + " clearing detaches the exchange, so the server may finish with it afterwards."
                    : "")
                    + closingNote());
        }
    }

    private static String closingNote() {
        java.util.Set<String> closing = RunClients.stillClosing();
        return closing.isEmpty() ? "" : ". Earlier rows' clients were still closing and may have sent it: " + closing;
    }

    boolean hasMockServer() {
        return server != null;
    }

    protected S3Server mockServer() {
        return server;
    }

    protected void assertTotalRequests(int expected) {
        assertTotalRequests(expected, false);
    }

    protected void assertTotalRequests(int expected, boolean awaitLate) {
        if (awaitLate) {
            server.awaitExchangeCount(expected, S3Server.Inclusion.REGISTERED,
                    LATE_REQUEST_TIMEOUT_MILLIS);
        }
        assertThat(server.requestCount()).as(() -> "unexpected request count; requests were: " + server.requests())
                .isEqualTo(expected);
        server.clearExchanges();
    }

    protected void assertSettledRequestCount(int expected) {
        server.awaitExchangeCount(expected, S3Server.Inclusion.SETTLED, LATE_REQUEST_TIMEOUT_MILLIS);
        server.awaitQuiescence(SETTLE_IDLE_MILLIS, SETTLE_TIMEOUT_MILLIS);
        assertTotalRequests(expected);
    }

    protected void awaitWireQuiescence() {
        server.awaitQuiescence(SETTLE_IDLE_MILLIS, SETTLE_TIMEOUT_MILLIS);
    }

    protected AwsCredentialsProvider credentials() {
        return DUMMY_CREDS;
    }

    protected S3Client syncClient(HttpClient.Type type) {
        return clientBuilder(type).buildSync();
    }

    protected S3Client syncClient(ClientConfig config) {
        S3Client built;
        ClientBuilder builder = rowBuilder();
        try {
            built = config.buildSync(builder);
        } catch (RuntimeException e) {
            throw unbuildable(config, e);
        }
        return (S3Client) keep(built);
    }

    protected S3AsyncClient asyncClient(ClientConfig config) {
        HttpClient.Type type = config.value(HttpClientFeature.class);
        if (!type.isAsync()) {
            throw new IllegalStateException("asyncClient(config) needs an async HTTP client, and the row's"
                    + " configuration [" + config.describe() + "] selects " + type);
        }
        S3AsyncClient built;
        ClientBuilder builder = rowBuilder();
        try {
            built = config.buildAsync(builder);
        } catch (RuntimeException e) {
            throw unbuildable(config, e);
        }
        return (S3AsyncClient) keep(built);
    }

    private boolean isProvocationRow() {
        return getClass().getPackage().getName().equals(S3TestBase.class.getPackage().getName() + ".concurrency.provocation");
    }

    private ClientBuilder newBuilder() {
        Optional<MockTransport> transport = MockTransport.installed();
        ClientBuilder builder = new ClientBuilder(transport.isPresent() ? NO_PORT : server.port())
                .credentials(credentials())
                .region(region());
        builder.setSyncTransport(syncTransport());
        if (isProvocationRow()) {
            builder.setNettyEventLoopThreads(PROVOCATION_NETTY_EVENT_LOOPS);
        }
        Iteration current = iteration;
        if (current != null) {
            builder.onBuilt(current.clients::add);
        }
        builder.setMockTransportClient(transport.map(t -> t.asyncHttpClient(server)).orElse(null));
        return builder;
    }

    public static boolean mockTransportRun() {
        return MockTransport.installed().isPresent();
    }

    protected ClientBuilder clientBuilder(HttpClient.Type type) {
        Iteration current = iteration;
        if (current != null) {
            current.futures.unrecorded("the test built a client of its own, whose calls are not recorded");
        }
        ClientBuilder builder = newBuilder();
        HttpClient.apply(builder, type);
        return builder;
    }

    protected static boolean isManagedCrt(S3AsyncClient client) {
        return CallerFutures.unwrap(client).getClass().getSimpleName().contains("Crt");
    }

    protected static boolean sendsAfterReturning(ConfiguredClient c) {
        return c.asyncClient() != null && (isManagedCrt(c.asyncClient()) || c.value(MultipartFeature.class) != null);
    }

    protected ConfiguredClient client(ClientConfig config) {
        ConfiguredClient built;
        ClientBuilder builder = rowBuilder();
        try {
            built = config.buildConfigured(builder);
        } catch (RuntimeException e) {
            throw unbuildable(config, e);
        }
        return (ConfiguredClient) keep(built);
    }

    protected ClientSuccessOrFailure buildEither(ClientConfig config) {
        return (ClientSuccessOrFailure) keep(ClientBuilds.buildEither(config, rowBuilder()));
    }

    protected Payload payload(int size) {
        return Payload.ofSize(size);
    }

    private ClientBuilder rowBuilder() {
        ClientBuilder builder = newBuilder();
        if (iteration == null) {
            RunClients.Clients clients = runClients;
            if (clients == null) {
                throw new IllegalStateException(getClass().getName() + " builds a row's client outside a test that"
                        + " RunClients prepared (S3TestBase's @ExtendWith), so nothing would close it");
            }
            builder.onBuilt(clients::add);
        }
        return builder;
    }

    private Object keep(Object client) {
        Iteration current = iteration;
        return current != null ? recorded(client, current.futures) : client;
    }

    private static RuntimeException unbuildable(ClientConfig config, RuntimeException e) {
        ClientBuilds.rethrowIfEnvironmentFailure(config, e);
        Optional<KnownRefusal> refusal = KnownRefusal.explaining(config, e);
        if (!refusal.isPresent()) {
            return new IllegalStateException("building config [" + config.describe() + "] threw, and no KnownRefusal"
                    + " covers this configuration with that message: " + e, e);
        }
        return new UnbuildableCombination("skipped: config [" + config.describe()
                + "] is not a buildable combination (" + refusal.get() + "): " + e.getMessage(), e);
    }

    public static final class UnbuildableCombination extends TestAbortedException {
        private static final long serialVersionUID = 1L;

        UnbuildableCombination(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public final void runIteration(String row, Runnable body) {
        if (sink != null) {
            declaredBeforeIterations = sink.sourcesByKey();
            sink.close();
            sink = null;
        }
        ObservationSink opened = ObservationSink.open(row);
        opened.carrySources(declaredBeforeIterations);
        attachSink(opened);
        Iteration current = new Iteration();
        iteration = current;
        CallerFutures.activate(current.futures);
        java.util.Set<Thread> before = Thread.getAllStackTraces().keySet();
        Throwable failure = null;
        try {
            body.run();
        } catch (Throwable t) {
            failure = t;
        }
        try {
            finishIteration(current, before, failure);
        } finally {
            CallerFutures.deactivate(current.futures);
        }
    }

    private void finishIteration(Iteration current, java.util.Set<Thread> before, Throwable bodyFailure) {
        Throwable failure = bodyFailure;
        try {
            checkAfterTheTest(current, before);
            resetMockServer();
        } catch (RuntimeException | AssertionError e) {
            if (failure == null) {
                failure = e;
            } else {
                failure.addSuppressed(e);
            }
        } finally {
            iteration = null;
            expectedViolations.clear();
            if (sink != null) {
                sink.close();
                sink = null;
            }
            current.clients.forEach(S3TestBase::closeIfClient);
        }
        if (failure instanceof RuntimeException) {
            throw (RuntimeException) failure;
        }
        if (failure instanceof Error) {
            throw (Error) failure;
        }
        if (failure != null) {
            throw new IllegalStateException(failure);
        }
    }

    private static Object recorded(Object argument, CallerFutures futures) {
        if (argument instanceof ConfiguredClient && ((ConfiguredClient) argument).asyncClient() != null) {
            ConfiguredClient c = (ConfiguredClient) argument;
            S3AsyncClient async = CallerFutures.record(c.asyncClient(), futures);
            return new ConfiguredClient(new SyncOverAsync(async), async, c.config());
        }
        if (argument instanceof S3AsyncClient) {
            return CallerFutures.record((S3AsyncClient) argument, futures);
        }
        if (argument instanceof SyncOverAsync) {
            futures.unrecorded("the row takes an S3Client over an async client, whose calls are not recorded");
        }
        return argument;
    }

    private void checkAfterTheTest(Iteration current, java.util.Set<Thread> before) {
        ObservationSink mine = sink;
        current.futures.check(mine);
        long closedNanos = System.nanoTime();
        current.clients.forEach(S3TestBase::closeIfClient);
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (before.contains(t) || clientThreadPrefixes().stream().noneMatch(t.getName()::startsWith)) {
                continue;
            }
            mine.checked(Invariant.CLIENT_THREADS_END_AT_CLOSE);
            try {
                t.join(CLIENT_THREAD_END_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                mine.harnessError("invariants 9 and 10 were cut short: interrupted while waiting for "
                        + t.getName() + " to end");
                return;
            }
            if (t.isAlive()) {
                mine.record(new Observation(Invariant.CLIENT_THREADS_END_AT_CLOSE, "thread " + t.getName()
                        + " is still alive " + CLIENT_THREAD_END_MILLIS + " ms after the client was closed, in "
                        + Arrays.stream(t.getStackTrace()).limit(8).map(String::valueOf).collect(Collectors.toList())));
            }
        }
        List<CapturedExchange> wire = new java.util.ArrayList<>(wireHistory());
        server.exchanges().stream().filter(CapturedExchange::inFlight).forEach(wire::add);
        for (CapturedExchange e : wire) {
            mine.checked(Invariant.CLIENT_THREADS_END_AT_CLOSE);
            if (sdkStartNanos(e) > closedNanos) {
                mine.record(new Observation(Invariant.CLIENT_THREADS_END_AT_CLOSE, e.request().method() + " "
                        + e.request().path() + " started after the client was closed"));
            }
        }
        String unrecorded = current.futures.unrecordedReason();
        java.util.OptionalLong last = current.futures.lastCompletionNanos();
        if (unrecorded != null || !last.isPresent()) {
            LOG.info("runtime-checks {} | invariant 9 not judged: {}", mine.owner(),
                    unrecorded != null ? unrecorded : "no future the client returned completed");
            return;
        }
        for (CapturedExchange e : wire) {
            mine.checked(Invariant.NO_REQUEST_AFTER_THE_CALLER_FUTURE);
            if (startsAfterTheOutcome(e, last.getAsLong(), closedNanos, current.futures::handedOverAfterTheOutcome)
                    && !S3RequestFilters.abortMultipartUpload().test(e.request())) {
                mine.record(new Observation(Invariant.NO_REQUEST_AFTER_THE_CALLER_FUTURE, e.request().method() + " "
                        + e.request().path() + queryOf(e.request())
                        + " started after the last future the client returned completed" + handOver(e, last.getAsLong())));
            }
        }
    }

    static boolean startsAfterTheOutcome(CapturedExchange e, long completedNanos, long closedNanos,
                                         LongPredicate handedOverAfterTheOutcome) {
        long handed = e.handedOverNanos();
        if (handed >= 0) {
            return handed <= closedNanos && handedOverAfterTheOutcome.test(handed);
        }
        return e.startNanos() > completedNanos && e.startNanos() <= closedNanos;
    }

    static long sdkStartNanos(CapturedExchange e) {
        return e.handedOverNanos() >= 0 ? e.handedOverNanos() : e.startNanos();
    }

    private static String queryOf(CapturedRequest request) {
        StringBuilder q = new StringBuilder();
        request.queryParameters().forEach((name, values) -> {
            for (String v : values) {
                q.append(q.length() == 0 ? '?' : '&').append(name);
                if (v != null && !v.isEmpty()) {
                    q.append('=').append(v);
                }
            }
        });
        return q.toString();
    }

    private static List<String> clientThreadPrefixes() {
        List<String> prefixes = new ArrayList<>();
        prefixes.add(SDK_THREAD_PREFIX);
        MockTransport.installed().ifPresent(t -> prefixes.addAll(t.clientThreadPrefixes()));
        return prefixes;
    }

    private static String handOver(CapturedExchange e, long completedNanos) {
        long handed = e.handedOverNanos();
        if (handed < 0) {
            return "";
        }
        long delta = handed - completedNanos;
        return "; the SDK handed it to the transport " + Math.abs(delta) + " virtual ns "
                + (delta < 0 ? "before" : "after") + " that future completed, and the transport began serving it "
                + (e.startNanos() - completedNanos) + " virtual ns after";
    }

    private static void closeIfClient(Object argument) {
        if (argument instanceof ConfiguredClient) {
            ConfiguredClient configured = (ConfiguredClient) argument;
            closeIfClient(configured.asyncClient());
            closeIfClient(configured.client());
        } else if (argument instanceof SdkAutoCloseable) {
            ((SdkAutoCloseable) argument).close();
        }
    }

    protected static void expectS3Error(String errorCode, ThrowingCallable action) {
        Throwable thrown = assertThatExceptionOfType(Throwable.class).isThrownBy(action).actual();
        Throwable cause = (thrown instanceof ExecutionException || thrown instanceof CompletionException)
                && thrown.getCause() != null
                ? thrown.getCause()
                : thrown;
        S3Exception ex = assertThat(cause).asInstanceOf(type(S3Exception.class)).actual();
        assertThat(ex.awsErrorDetails().errorCode()).isEqualTo(errorCode);
    }

    protected static <T extends Throwable> T expectThrows(Class<T> expected, ThrowingCallable action) {
        T thrown = assertThatExceptionOfType(expected).isThrownBy(action).actual();
        if (!(thrown instanceof S3Exception)) {
            LOG.info("SDK rejected the request/response client-side: {}", thrown.toString());
        }
        return thrown;
    }
}
