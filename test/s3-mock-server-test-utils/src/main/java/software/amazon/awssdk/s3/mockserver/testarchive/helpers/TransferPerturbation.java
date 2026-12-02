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

package software.amazon.awssdk.s3.mockserver.testarchive.helpers;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.MockResponder;
import software.amazon.awssdk.s3.mockserver.server.Request;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.server.helpers.PerturbingResponder;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;

public final class TransferPerturbation {

    public static final int CONCURRENT = 6;

    public static final int STRESS_ROUNDS = 3;

    public static final long TRANSFER_TIMEOUT_SECONDS = 300;

    private TransferPerturbation() {
    }

    public static String nullResponseMessage(String key) {
        return key + " completed with a null GetObjectResponse";
    }

    public static PerturbingResponder.Plan plan(long seed, Predicate<Request> forcedFailure,
                                                Predicate<String> forcedReorder) {
        return PerturbingResponder.Plan.builder(seed)
                .errorPercent(25)
                .maxJitterMillis(40)
                .reorder(50, 60)
                .alwaysFailFirstArrivalOf(forcedFailure)
                .alwaysReorder(forcedReorder)
                .build();
    }

    public static PerturbingResponder.Plan none(long seed) {
        return PerturbingResponder.Plan.builder(seed).build();
    }

    public static void requireReached(PerturbingResponder.Ledger ledger) {
        if (ledger.injectedErrors() == 0) {
            throw new AssertionError("the perturbation injected no error: " + ledger);
        }
        if (ledger.rankedRequests() > 0 && ledger.reorderedAnswers() == 0) {
            throw new AssertionError("parts were sent but none was answered out of order: " + ledger);
        }
    }

    public static int expectedRequests(PerturbingResponder.Ledger ledger) {
        return ledger.identities() + ledger.injectedErrors();
    }

    public static List<MockResponder> uploadResponders() {
        return PutMpuMockResponders.uploadResponders(false);
    }

    public static Map<String, Throwable> failures(Map<String, CompletableFuture<?>> transfers) {
        Map<String, Throwable> failed = new LinkedHashMap<>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TRANSFER_TIMEOUT_SECONDS);
        boolean interrupted = false;
        for (Map.Entry<String, CompletableFuture<?>> transfer : transfers.entrySet()) {
            if (interrupted) {
                transfer.getValue().cancel(true);
                failed.put(transfer.getKey(), new InterruptedException("not waited for: the row was interrupted"));
                continue;
            }
            try {
                if (S3TestBase.mockTransportRun()) {
                    transfer.getValue().get();
                } else {
                    transfer.getValue().get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                }
            } catch (ExecutionException e) {
                failed.put(transfer.getKey(), e.getCause() != null ? e.getCause() : e);
            } catch (TimeoutException e) {
                transfer.getValue().cancel(true);
                failed.put(transfer.getKey(), new AssertionError("did not finish in " + TRANSFER_TIMEOUT_SECONDS
                        + " s"));
            } catch (InterruptedException e) {
                interrupted = true;
                Thread.currentThread().interrupt();
                transfer.getValue().cancel(true);
                failed.put(transfer.getKey(), e);
            } catch (RuntimeException e) {
                failed.put(transfer.getKey(), e);
            }
        }
        return failed;
    }

    public static void assertStoredUnderItsKey(S3Server server, String key, Payload source,
                                               PerturbingResponder.Ledger ledger) {
        byte[] expected = source.toByteArray(0, Math.min(64, source.size()));
        List<String> mismatches = new ArrayList<>();
        boolean found = false;
        for (CapturedExchange exchange : server.exchanges()) {
            CapturedRequest request = exchange.request();
            if (!"PUT".equals(request.method()) || !request.path().endsWith("/" + key) || exchange.response() == null
                    || exchange.response().statusCode() / 100 != 2) {
                continue;
            }
            List<String> parts = request.queryParameters().get("partNumber");
            String part = parts == null || parts.isEmpty() ? null : parts.get(0);
            if (part != null && !"1".equals(part)) {
                continue;
            }
            byte[] body = request.decodedBody() != null ? request.decodedBody() : request.rawBody();
            found = true;
            if (!Arrays.equals(expected, Arrays.copyOf(body, Math.min(body.length, expected.length)))) {
                mismatches.add((part == null ? "PutObject" : "UploadPart 1") + " of " + body.length + " captured bytes");
            }
        }
        if (!found || !mismatches.isEmpty()) {
            throw new AssertionError(key + (found ? " stored another source's bytes: " + mismatches
                    : " has no 2xx PutObject or first UploadPart") + ", under " + ledger);
        }
    }

    public static void assertNothingDeleted(S3Server server, PerturbingResponder.Ledger ledger) {
        List<String> deletes = new ArrayList<>();
        for (CapturedExchange exchange : server.exchanges()) {
            if ("DELETE".equals(exchange.request().method())) {
                deletes.add("DELETE " + exchange.request().path());
            }
        }
        if (!deletes.isEmpty()) {
            throw new AssertionError("the transfers did not fail, yet the client sent " + deletes + ", under " + ledger);
        }
    }

    public static String describe(Map<String, Throwable> failed) {
        List<String> lines = new ArrayList<>();
        failed.forEach((name, cause) -> lines.add(name + ": " + cause));
        return failed.size() + " transfer(s) failed: " + String.join("; ", lines);
    }
}
