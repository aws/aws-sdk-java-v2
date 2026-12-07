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

package software.amazon.awssdk.s3.mockserver.server;

import java.net.InetAddress;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import software.amazon.awssdk.utils.SdkAutoCloseable;

public interface S3Server extends SdkAutoCloseable {

    String HOST = InetAddress.getLoopbackAddress().getHostAddress();

    enum Inclusion {
        REGISTERED,
        SETTLED
    }

    int port();

    void enqueueResponse(Response response);

    void enqueueResponder(MockResponder responder);

    void enqueueResponder(Predicate<Request> filter, BiFunction<Request, byte[], Response> producer);

    List<String> unmatchedMockRequests();

    void clearPendingResponses();

    List<ServedVersion> servedVersions();

    void reset();

    List<CapturedExchange> takeExchanges();

    List<CapturedRequest> takeRequests();

    List<CapturedExchange> exchanges();

    List<CapturedRequest> requests();

    int requestCount();

    int exchangeCount(Inclusion inclusion);

    CapturedExchange exchangeMatching(Predicate<CapturedRequest> predicate);

    List<CapturedExchange> exchangesMatching(Predicate<CapturedRequest> predicate);

    List<CapturedRequest> requestsMatching(Predicate<CapturedRequest> predicate);

    List<CapturedExchange> history();

    void clearExchanges();

    int awaitExchangeCount(int target, Inclusion inclusion, long timeoutMillis);

    int awaitQuiescence(long idleMillis, long timeoutMillis);
}
