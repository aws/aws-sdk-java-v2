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

package software.amazon.awssdk.s3.mockserver.testarchive.functional.downloadStreams;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.NettyNio;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.ExchangeState;
import software.amazon.awssdk.s3.mockserver.server.MockResponder;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.StoredObject;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

public class AsyncGetConnectionClosedMidBodyTest extends S3TestBase {

    private static final String KEY = "download-streams/connection-closed-mid-body";

    private static final StoredObject OBJECT = StoredObject.singlePutCrc32(64 * 1024);

    private static final long SETTLE_MILLIS = 30_000;

    static Stream<Arguments> nettyNioWithoutRetries() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, NettyNio.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("nettyNioWithoutRetries")
    void getObject_toBytesConnectionClosedMidBody_futureFailsWithContentLengthError(ClientConfig config) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        int declared = registerClosingMidBody();

        CompletableFuture<ResponseBytes<GetObjectResponse>> future =
                s3.getObject(b -> b.bucket(bucket()).key(KEY), AsyncResponseTransformer.toBytes());
        Throwable raised = null;
        try {
            future.get(SETTLE_MILLIS, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            raised = e.getCause();
        }
        Throwable failure = raised;
        assertThat(failure).as("the toBytes() future failed when the connection closed mid-body").isNotNull();
        assertThat(chainMentions(failure, "content-length of " + declared + " bytes"))
                .as(() -> "the failure names the declared Content-Length: " + causeChain(failure)).isTrue();
        closedExchange(declared);
        assertTotalRequests(1);
    }

    private int registerClosingMidBody() {
        mockServer().enqueueResponder(MockResponder.of(
                request -> "GET".equalsIgnoreCase(request.method()) && GetMockResponders.matchesKey(request, KEY),
                (request, ignored) -> {
                    Response full = GetMockResponders.respond(request, OBJECT);
                    byte[] whole = full.body();
                    return full.toBuilder()
                            .header("Content-Length", String.valueOf(whole.length))
                            .body(Arrays.copyOf(whole, whole.length / 2))
                            .build();
                }));
        return declaredLength();
    }

    private static int declaredLength() {
        return OBJECT.size() + AbstractGetBodyTest.MD5_SUFFIX;
    }

    private CapturedExchange closedExchange(int declared) {
        mockServer().awaitExchangeCount(1, S3Server.Inclusion.SETTLED, SETTLE_MILLIS);
        CapturedExchange exchange = mockServer().exchangeMatching(S3RequestFilters.getObject());
        assertThat(exchange.response().header("Content-Length"))
                .as(() -> "the response head declared the whole body, of which half was sent")
                .isEqualTo(String.valueOf(declared));
        assertThat(exchange.state()).as("the server ended the exchange short of its Content-Length and closed the connection")
                .isEqualTo(ExchangeState.FAILED);
        return exchange;
    }

    private static boolean chainMentions(Throwable raised, String text) {
        for (Throwable t = raised; t != null && t != t.getCause(); t = t.getCause()) {
            if (t.getMessage() != null && t.getMessage().toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static String causeChain(Throwable raised) {
        StringBuilder chain = new StringBuilder();
        for (Throwable t = raised; t != null && t != t.getCause(); t = t.getCause()) {
            chain.append(t).append(" | ");
        }
        return chain.toString();
    }
}
