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

package software.amazon.awssdk.s3.mockserver.server.helpers.fsx;

import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.MockResponder;
import software.amazon.awssdk.s3.mockserver.server.Request;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.server.ServedVersion;
import software.amazon.awssdk.s3.mockserver.server.helpers.AccessPoint;

public final class FsxMockServer implements S3Server {

    private final S3Server server;
    private final FsxProfile profile;
    private final AccessPoint accessPoint;
    private final FsxProfile.Deployment deployment;

    private FsxMockServer(S3Server server, FsxProfile profile, AccessPoint accessPoint,
                          FsxProfile.Deployment deployment) {
        this.server = Objects.requireNonNull(server, "server");
        this.profile = Objects.requireNonNull(profile, "profile");
        this.accessPoint = Objects.requireNonNull(accessPoint, "accessPoint");
        this.deployment = Objects.requireNonNull(deployment, "deployment");
    }

    public static FsxMockServer of(S3Server server, FsxProfile profile, AccessPoint accessPoint,
                                   FsxProfile.Deployment deployment) {
        return new FsxMockServer(server, profile, accessPoint, deployment);
    }

    public FsxProfile profile() {
        return profile;
    }

    public FsxProfile.Deployment deployment() {
        return deployment;
    }

    @Override
    public int port() {
        return server.port();
    }

    @Override
    public void enqueueResponse(Response response) {
        throw new UnsupportedOperationException("a canned response answers no particular request, so "
                + profile + " cannot reshape it; register a responder");
    }

    @Override
    public void enqueueResponder(MockResponder responder) {
        server.enqueueResponder(profile.responder(responder, accessPoint, deployment));
    }

    @Override
    public void enqueueResponder(Predicate<Request> filter, BiFunction<Request, byte[], Response> producer) {
        enqueueResponder(MockResponder.of(filter, producer));
    }

    @Override
    public List<String> unmatchedMockRequests() {
        return server.unmatchedMockRequests();
    }

    @Override
    public void clearPendingResponses() {
        server.clearPendingResponses();
    }

    @Override
    public List<ServedVersion> servedVersions() {
        return server.servedVersions();
    }

    @Override
    public void reset() {
        server.reset();
    }

    @Override
    public List<CapturedExchange> takeExchanges() {
        return server.takeExchanges();
    }

    @Override
    public List<CapturedRequest> takeRequests() {
        return server.takeRequests();
    }

    @Override
    public List<CapturedExchange> exchanges() {
        return server.exchanges();
    }

    @Override
    public List<CapturedRequest> requests() {
        return server.requests();
    }

    @Override
    public int requestCount() {
        return server.requestCount();
    }

    @Override
    public int exchangeCount(Inclusion inclusion) {
        return server.exchangeCount(inclusion);
    }

    @Override
    public CapturedExchange exchangeMatching(Predicate<CapturedRequest> predicate) {
        return server.exchangeMatching(predicate);
    }

    @Override
    public List<CapturedExchange> exchangesMatching(Predicate<CapturedRequest> predicate) {
        return server.exchangesMatching(predicate);
    }

    @Override
    public List<CapturedRequest> requestsMatching(Predicate<CapturedRequest> predicate) {
        return server.requestsMatching(predicate);
    }

    @Override
    public List<CapturedExchange> history() {
        return server.history();
    }

    @Override
    public void clearExchanges() {
        server.clearExchanges();
    }

    @Override
    public int awaitExchangeCount(int target, Inclusion inclusion, long timeoutMillis) {
        return server.awaitExchangeCount(target, inclusion, timeoutMillis);
    }

    @Override
    public int awaitQuiescence(long idleMillis, long timeoutMillis) {
        return server.awaitQuiescence(idleMillis, timeoutMillis);
    }

    @Override
    public void close() {
    }
}
