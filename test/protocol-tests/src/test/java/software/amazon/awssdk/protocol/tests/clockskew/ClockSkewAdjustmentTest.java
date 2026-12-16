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

package software.amazon.awssdk.protocol.tests.clockskew;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static java.time.temporal.ChronoUnit.HOURS;
import static java.time.temporal.ChronoUnit.MINUTES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.junit.WireMockRule;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import java.net.URI;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.SdkGlobalTime;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.protocoljsonrpc.ProtocolJsonRpcAsyncClient;
import software.amazon.awssdk.services.protocoljsonrpc.ProtocolJsonRpcClient;
import software.amazon.awssdk.services.protocoljsonrpc.model.AllTypesResponse;
import software.amazon.awssdk.utils.DateUtils;

@SuppressWarnings("deprecation")
public class ClockSkewAdjustmentTest {
    private static final String SCENARIO = "scenario";
    private static final String PATH = "/";
    private static final String JSON_BODY = "{\"StringMember\":\"foo\"}";

    @Rule
    public WireMockRule wireMock = new WireMockRule(0);

    private ProtocolJsonRpcClient client;
    private ProtocolJsonRpcAsyncClient asyncClient;
    private int originalGlobalTimeOffset;

    @Before
    public void setupClient() {
        originalGlobalTimeOffset = SdkGlobalTime.getGlobalTimeOffset();
        SdkGlobalTime.setGlobalTimeOffset(0);
        client = createClient(1);
        asyncClient = createAsyncClient(1);
    }

    @After
    public void closeClients() {
        client.close();
        asyncClient.close();
        SdkGlobalTime.setGlobalTimeOffset(originalGlobalTimeOffset);
    }

    @Test
    public void clockSkewErrorCodes_retryWithCorrectedTime() {
        for (String errorCode : Arrays.asList("InvalidSignatureException",
                                              "SignatureDoesNotMatch",
                                              "AuthFailure",
                                              "RequestTimeTooSkewed",
                                              "AccessDeniedException")) {
            assertAdjusts(Instant.now().plus(5, MINUTES), 400, errorCode);
        }
    }

    @Test
    public void negativeClockSkew_retriesWithCorrectedTime() {
        assertAdjusts(Instant.now().minus(5, MINUTES), 400, "RequestTimeTooSkewed");
    }

    @Test
    public void statusWithoutClockSkewErrorCode_doesNotRetry() {
        assertDoesNotRetry(Instant.now().plus(1, HOURS), 403, "");
    }

    @Test
    public void unrecognizedErrorCode_doesNotRetry() {
        assertDoesNotRetry(Instant.now().plus(1, HOURS), 400, "RequestExpired");
        assertDoesNotRetry(Instant.now().plus(1, HOURS), 400, "RequestInTheFuture");
    }

    @Test
    public void clockSkewBelowThreshold_doesNotRetry() {
        assertDoesNotRetry(Instant.now().plus(3, MINUTES), 400, "InvalidSignatureException");
    }

    @Test
    public void successfulResponse_updatesNextOperation() {
        assertSuccessfulResponseUpdatesClock(() -> client.allTypes());
        assertSuccessfulResponseUpdatesClock(() -> asyncClient.allTypes().join());
    }

    @Test
    public void responseWithAgeHeader_doesNotRetryOrUpdate() {
        assertCachedResponseIsIgnored(() -> client.allTypes());
        assertCachedResponseIsIgnored(() -> asyncClient.allTypes().join());
    }

    @Test
    public void clockSkewErrorWithoutRetryBudget_updatesNextOperation() {
        try (ProtocolJsonRpcClient noRetryClient = createClient(0)) {
            assertFailedResponseUpdatesClock(noRetryClient::allTypes);
        }

        try (ProtocolJsonRpcAsyncClient noRetryClient = createAsyncClient(0)) {
            assertFailedResponseUpdatesClock(() -> noRetryClient.allTypes().join());
        }
    }

    @Test
    public void clockSkewCorrectionDisabled_doesNotRetryOrUpdate() {
        SdkGlobalTime.setGlobalTimeOffset(3600);

        try (ProtocolJsonRpcClient disabledClient = createClient(1, false)) {
            assertClockSkewCorrectionIsDisabled(disabledClient::allTypes);
        }

        try (ProtocolJsonRpcAsyncClient disabledClient = createAsyncClient(1, false)) {
            assertClockSkewCorrectionIsDisabled(() -> disabledClient.allTypes().join());
        }

        assertThat(SdkGlobalTime.getGlobalTimeOffset()).isEqualTo(3600);
    }

    private void assertSuccessfulResponseUpdatesClock(Runnable call) {
        Instant serviceTime = Instant.now().plus(7, HOURS);

        stubForResponse(serviceTime, 200, "");
        call.run();

        stubForResponse(Instant.now(), 200, "");
        call.run();

        assertSigningDateApproximatelyEquals(getRecordedRequests().get(0), serviceTime);
    }

    private void assertCachedResponseIsIgnored(Runnable call) {
        Instant serviceTime = Instant.now().plus(7, HOURS);

        stubForResponse(serviceTime, 400, "RequestTimeTooSkewed", true);
        assertThatThrownBy(call::run).isInstanceOfAny(SdkException.class, CompletionException.class);
        assertThat(getRecordedRequests()).hasSize(1);

        stubForResponse(Instant.now(), 200, "");
        call.run();
        assertSigningDateApproximatelyEquals(getRecordedRequests().get(0), Instant.now());
    }

    private void assertFailedResponseUpdatesClock(Runnable call) {
        Instant actualTime = Instant.now();
        Instant serviceTime = actualTime.plus(7, HOURS);

        stubForResponse(serviceTime, 400, "RequestTimeTooSkewed");
        assertThatThrownBy(call::run).isInstanceOfAny(SdkException.class, CompletionException.class);

        stubForResponse(actualTime, 200, "");
        call.run();
        assertSigningDateApproximatelyEquals(getRecordedRequests().get(0), serviceTime);
    }

    private void assertClockSkewCorrectionIsDisabled(Runnable call) {
        Instant clientTime = Instant.now();
        Instant serviceTime = clientTime.plus(7, HOURS);

        stubForResponse(serviceTime, 400, "RequestTimeTooSkewed");
        assertThatThrownBy(call::run).isInstanceOfAny(SdkException.class, CompletionException.class);
        assertThat(getRecordedRequests()).hasSize(1);
        assertSigningDateApproximatelyEquals(getRecordedRequests().get(0), clientTime);

        stubForResponse(Instant.now(), 200, "");
        call.run();
        assertSigningDateApproximatelyEquals(getRecordedRequests().get(0), clientTime);
    }

    private void assertDoesNotRetry(Instant serviceTime, int statusCode, String errorCode) {
        assertDoesNotRetry(serviceTime, statusCode, errorCode, () -> client.allTypes());
        assertDoesNotRetry(serviceTime, statusCode, errorCode, () -> asyncClient.allTypes().join());
    }

    private void assertDoesNotRetry(Instant serviceTime,
                                    int statusCode,
                                    String errorCode,
                                    Runnable methodCall) {
        stubForResponse(serviceTime, statusCode, errorCode);

        assertThatThrownBy(methodCall::run).isInstanceOfAny(SdkException.class, CompletionException.class);
        assertThat(getRecordedRequests()).hasSize(1);
    }

    private void assertAdjusts(Instant serviceTime, int statusCode, String errorCode) {
        assertAdjusts(serviceTime, statusCode, errorCode, () -> client.allTypes());
        assertAdjusts(serviceTime, statusCode, errorCode, () -> asyncClient.allTypes().join());
    }

    private void assertAdjusts(Instant serviceTime,
                               int statusCode,
                               String errorCode,
                               Supplier<AllTypesResponse> methodCall) {
        stubForClockSkewFailureThenSuccess(serviceTime, statusCode, errorCode);
        assertThat(methodCall.get().stringMember()).isEqualTo("foo");

        List<LoggedRequest> requests = getRecordedRequests();
        assertThat(requests).hasSize(2);
        assertSigningDateApproximatelyEquals(requests.get(1), serviceTime);
    }

    private Instant parseSigningDate(String signatureDate) {
        return Instant.from(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
                                             .withZone(ZoneId.of("UTC"))
                                             .parse(signatureDate));
    }

    private void stubForResponse(Instant serviceTime, int statusCode, String errorCode) {
        stubForResponse(serviceTime, statusCode, errorCode, false);
    }

    private void stubForResponse(Instant serviceTime, int statusCode, String errorCode, boolean cached) {
        WireMock.reset();

        ResponseDefinitionBuilder response = aResponse()
            .withStatus(statusCode)
            .withHeader("x-amzn-ErrorType", errorCode)
            .withHeader("Date", DateUtils.formatRfc822Date(serviceTime))
            .withBody("{}");
        if (cached) {
            response.withHeader("Age", "0");
        }

        stubFor(post(urlEqualTo(PATH)).willReturn(response));
    }

    private void stubForClockSkewFailureThenSuccess(Instant serviceTime, int statusCode, String errorCode) {
        WireMock.reset();

        stubFor(post(urlEqualTo(PATH))
                    .inScenario(SCENARIO)
                    .whenScenarioStateIs(Scenario.STARTED)
                    .willSetStateTo("1")
                    .willReturn(aResponse()
                                    .withStatus(statusCode)
                                    .withHeader("x-amzn-ErrorType", errorCode)
                                    .withHeader("Date", DateUtils.formatRfc822Date(serviceTime))
                                    .withBody("{}")));

        stubFor(post(urlEqualTo(PATH))
                    .inScenario(SCENARIO)
                    .whenScenarioStateIs("1")
                    .willSetStateTo("2")
                    .willReturn(aResponse()
                                    .withStatus(200)
                                    .withBody(JSON_BODY)));
    }

    private void assertSigningDateApproximatelyEquals(LoggedRequest request, Instant expectedTime) {
        assertThat(parseSigningDate(request.getHeader("X-Amz-Date")))
            .isBetween(expectedTime.minusSeconds(10), expectedTime.plusSeconds(10));
    }

    private List<LoggedRequest> getRecordedRequests() {
        return findAll(postRequestedFor(urlEqualTo(PATH)));
    }

    private ProtocolJsonRpcClient createClient(int retryCount) {
        return createClient(retryCount, true);
    }

    private ProtocolJsonRpcClient createClient(int retryCount, boolean clockSkewCorrectionEnabled) {
        return ProtocolJsonRpcClient.builder()
                                    .credentialsProvider(StaticCredentialsProvider.create(
                                        AwsBasicCredentials.create("akid", "skid")))
                                    .region(Region.US_EAST_1)
                                    .endpointOverride(URI.create("http://localhost:" + wireMock.port()))
                                    .overrideConfiguration(c -> c.retryStrategy(r -> r.maxAttempts(retryCount + 1))
                                                                         .clockSkewCorrectionEnabled(
                                                                             clockSkewCorrectionEnabled))
                                    .build();
    }

    private ProtocolJsonRpcAsyncClient createAsyncClient(int retryCount) {
        return createAsyncClient(retryCount, true);
    }

    private ProtocolJsonRpcAsyncClient createAsyncClient(int retryCount, boolean clockSkewCorrectionEnabled) {
        return ProtocolJsonRpcAsyncClient.builder()
                                         .credentialsProvider(StaticCredentialsProvider.create(
                                             AwsBasicCredentials.create("akid", "skid")))
                                         .region(Region.US_EAST_1)
                                         .endpointOverride(URI.create("http://localhost:" + wireMock.port()))
                                         .overrideConfiguration(c -> c.retryStrategy(r -> r.maxAttempts(retryCount + 1))
                                                                              .clockSkewCorrectionEnabled(
                                                                                  clockSkewCorrectionEnabled))
                                         .build();
    }
}
