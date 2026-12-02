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

package software.amazon.awssdk.s3.mockserver.server.helpers;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import software.amazon.awssdk.s3.mockserver.server.CapturedBody;
import software.amazon.awssdk.s3.mockserver.server.MockResponder;
import software.amazon.awssdk.s3.mockserver.server.Request;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.server.ServedVersion;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;

public final class PerturbingResponder implements MockResponder {

    private static final Logger LOG = LogManager.getLogger(PerturbingResponder.class);

    private final MockResponder inner;
    private final Plan plan;
    private final Ledger ledger;

    PerturbingResponder(MockResponder inner, Plan plan, Ledger ledger) {
        this.inner = Objects.requireNonNull(inner, "inner");
        this.plan = Objects.requireNonNull(plan, "plan");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
    }

    public static Ledger register(S3Server server, Plan plan, List<MockResponder> responders) {
        Ledger ledger = new Ledger(plan);
        for (MockResponder responder : responders) {
            server.enqueueResponder(new PerturbingResponder(responder, plan, ledger));
        }
        return ledger;
    }

    @Override
    public boolean matches(Request request) {
        return inner.matches(request);
    }

    @Override
    public Response respond(Request request, byte[] body) {
        throw new UnsupportedOperationException("the mock server calls respond(Request, CapturedBody)");
    }

    @Override
    public Response respond(Request request, CapturedBody body) {
        String identity = identity(request);
        int arrival = ledger.arrive(identity);
        if (!"DELETE".equals(request.method())) {
            long latency = plan.latencyMillis(request, identity);
            if (rankOf(request, plan.rankBytes) >= 1) {
                ledger.ranked.incrementAndGet();
                if (plan.reordersPart(request)) {
                    ledger.reordered.incrementAndGet();
                }
            }
            if (latency > 0) {
                ledger.delayed.incrementAndGet();
                sleep(latency);
            }
            if (arrival == 0 && plan.failsFirstArrival(request, identity)) {
                ledger.errors.incrementAndGet();
                ledger.failed.add(identity);
                LOG.info("perturbation seed {}: 500 on the first arrival of {}", plan.seed(), identity);
                return PutMpuMockResponders.internalError();
            }
        }
        return inner.respond(request, body);
    }

    @Override
    public List<ServedVersion> servedVersions() {
        return inner.servedVersions();
    }

    static String identity(Request request) {
        String path = request.path();
        int q = path.indexOf('?');
        StringBuilder id = new StringBuilder(request.method()).append(' ')
                .append(q < 0 ? path : path.substring(0, q));
        if (q >= 0) {
            StringBuilder query = new StringBuilder();
            for (String pair : path.substring(q + 1).split("&")) {
                if (!pair.startsWith("uploadId=") && !pair.isEmpty()) {
                    query.append(query.length() == 0 ? "?" : "&").append(pair);
                }
            }
            id.append(query);
        }
        List<String> range = request.headers().get("Range");
        if (range != null && !range.isEmpty()) {
            id.append(" range=").append(range.get(0));
        }
        return id.toString();
    }

    static String objectOf(Request request) {
        String path = request.path();
        int q = path.indexOf('?');
        String bare = q < 0 ? path : path.substring(0, q);
        return bare.startsWith("/") ? bare.substring(1) : bare;
    }

    static long rankOf(Request request, long rankBytes) {
        String path = request.path();
        int q = path.indexOf('?');
        if (q >= 0) {
            for (String pair : path.substring(q + 1).split("&")) {
                if (pair.startsWith("partNumber=")) {
                    return Long.parseLong(pair.substring("partNumber=".length()));
                }
            }
        }
        List<String> range = request.headers().get("Range");
        if (range != null && !range.isEmpty() && range.get(0).startsWith("bytes=")) {
            String spec = range.get(0).substring("bytes=".length());
            int dash = spec.indexOf('-');
            if (dash > 0) {
                return 1 + Long.parseLong(spec.substring(0, dash)) / rankBytes;
            }
        }
        return -1;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static long mix(long z) {
        long x = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL;
        return x ^ (x >>> 31);
    }

    static long fnv(String s) {
        long h = 0xcbf29ce484222325L;
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            h ^= b & 0xff;
            h *= 0x100000001b3L;
        }
        return h;
    }

    public static final class Plan {
        private final long seed;
        private final int errorPercent;
        private final long maxJitterMillis;
        private final int reorderPercent;
        private final long reorderStepMillis;
        private final long rankBytes;
        private final int maxRank;
        private final Predicate<Request> forcedFailure;
        private final Predicate<String> forcedReorder;

        private Plan(Builder b) {
            this.seed = b.seed;
            this.errorPercent = b.errorPercent;
            this.maxJitterMillis = b.maxJitterMillis;
            this.reorderPercent = b.reorderPercent;
            this.reorderStepMillis = b.reorderStepMillis;
            this.rankBytes = b.rankBytes;
            this.maxRank = b.maxRank;
            this.forcedFailure = b.forcedFailure;
            this.forcedReorder = b.forcedReorder;
        }

        public static Builder builder(long seed) {
            return new Builder(seed);
        }

        public long seed() {
            return seed;
        }

        public boolean reorders(String object) {
            return forcedReorder.test(object) || percentile(seed, "reorder " + object) < reorderPercent;
        }

        boolean failsFirstArrival(Request request, String identity) {
            return forcedFailure.test(request) || percentile(seed, "error " + identity) < errorPercent;
        }

        boolean reordersPart(Request request) {
            return rankOf(request, rankBytes) >= 1 && reorders(objectOf(request));
        }

        long latencyMillis(Request request, String identity) {
            long jitter = maxJitterMillis == 0 ? 0
                    : Math.floorMod(mix(seed ^ fnv("latency " + identity)), maxJitterMillis + 1);
            long rank = rankOf(request, rankBytes);
            if (rank < 1 || !reorders(objectOf(request))) {
                return jitter;
            }
            return jitter + Math.max(0, maxRank - Math.min(rank, maxRank)) * reorderStepMillis;
        }

        private static int percentile(long seed, String what) {
            return (int) Math.floorMod(mix(seed ^ fnv(what)), 100L);
        }

        @Override
        public String toString() {
            return "Plan[seed=" + seed + ", errors=" + errorPercent + "%, jitter<=" + maxJitterMillis
                    + "ms, reorder=" + reorderPercent + "% of objects at " + reorderStepMillis + "ms/rank]";
        }

        public static final class Builder {
            private final long seed;
            private int errorPercent;
            private long maxJitterMillis;
            private int reorderPercent;
            private long reorderStepMillis;
            private long rankBytes = 8L * 1024 * 1024;
            private int maxRank = 8;
            private Predicate<Request> forcedFailure = r -> false;
            private Predicate<String> forcedReorder = o -> false;

            private Builder(long seed) {
                this.seed = seed;
            }

            public Builder errorPercent(int percent) {
                this.errorPercent = requirePercent(percent);
                return this;
            }

            public Builder maxJitterMillis(long millis) {
                this.maxJitterMillis = requireNonNegative(millis);
                return this;
            }

            public Builder reorder(int percent, long stepMillis) {
                this.reorderPercent = requirePercent(percent);
                this.reorderStepMillis = requireNonNegative(stepMillis);
                return this;
            }

            public Builder ranks(long bytes, int max) {
                if (bytes <= 0 || max <= 0) {
                    throw new IllegalArgumentException("rank bytes and max rank must be positive");
                }
                this.rankBytes = bytes;
                this.maxRank = max;
                return this;
            }

            public Builder alwaysFailFirstArrivalOf(Predicate<Request> where) {
                this.forcedFailure = Objects.requireNonNull(where, "where");
                return this;
            }

            public Builder alwaysReorder(Predicate<String> which) {
                this.forcedReorder = Objects.requireNonNull(which, "which");
                return this;
            }

            public Plan build() {
                return new Plan(this);
            }

            private static int requirePercent(int percent) {
                if (percent < 0 || percent > 100) {
                    throw new IllegalArgumentException("not a percentage: " + percent);
                }
                return percent;
            }

            private static long requireNonNegative(long value) {
                if (value < 0) {
                    throw new IllegalArgumentException("negative: " + value);
                }
                return value;
            }
        }
    }

    public static final class Ledger {
        private final Plan plan;
        private final Map<String, AtomicInteger> arrivals = new ConcurrentHashMap<>();
        private final Set<String> failed = ConcurrentHashMap.newKeySet();
        private final AtomicInteger errors = new AtomicInteger();
        private final AtomicInteger delayed = new AtomicInteger();
        private final AtomicInteger reordered = new AtomicInteger();
        private final AtomicInteger ranked = new AtomicInteger();

        Ledger(Plan plan) {
            this.plan = plan;
        }

        int arrive(String identity) {
            return arrivals.computeIfAbsent(identity, k -> new AtomicInteger()).getAndIncrement();
        }

        public Plan plan() {
            return plan;
        }

        public int injectedErrors() {
            return errors.get();
        }

        public int delayedAnswers() {
            return delayed.get();
        }

        public int reorderedAnswers() {
            return reordered.get();
        }

        public int rankedRequests() {
            return ranked.get();
        }

        public int totalArrivals() {
            int total = 0;
            for (AtomicInteger n : arrivals.values()) {
                total += n.get();
            }
            return total;
        }

        public int identities() {
            return arrivals.size();
        }

        public Set<String> failedIdentities() {
            return Collections.unmodifiableSet(new LinkedHashSet<>(failed));
        }

        public int arrivals(String identity) {
            AtomicInteger n = arrivals.get(identity);
            return n == null ? 0 : n.get();
        }

        @Override
        public String toString() {
            return plan + ": " + errors.get() + " error(s) injected, " + delayed.get() + " answer(s) delayed, "
                    + reordered.get() + " of " + ranked.get() + " part answer(s) held back by rank, "
                    + arrivals.size() + " request identities";
        }
    }
}
