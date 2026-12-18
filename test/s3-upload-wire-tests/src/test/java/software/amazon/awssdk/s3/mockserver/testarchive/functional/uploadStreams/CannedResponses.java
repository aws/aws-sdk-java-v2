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

package software.amazon.awssdk.s3.mockserver.testarchive.functional.uploadStreams;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Request;
import com.github.tomakehurst.wiremock.matching.MatchResult;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.server.wiremock.MockS3;

final class CannedResponses {

    private static final AtomicLong SCENARIOS = new AtomicLong();

    private CannedResponses() {
    }

    static void inOrder(S3Server server, Response... responses) {
        if (!(server instanceof MockS3)) {
            for (Response response : responses) {
                server.enqueueResponse(response);
            }
            return;
        }
        MockS3 mock = (MockS3) server;
        String scenario = "mockserver-canned-" + SCENARIOS.incrementAndGet();
        for (int i = 0; i < responses.length; i++) {
            mock.stubFor(any(anyUrl())
                    .inScenario(scenario)
                    .whenScenarioStateIs(i == 0 ? Scenario.STARTED : "answer-" + i)
                    .willSetStateTo("answer-" + (i + 1))
                    .andMatching(CannedResponses::wholeBodyArrived)
                    .willReturn(definition(responses[i])));
        }
    }

    private static MatchResult wholeBodyArrived(Request request) {
        request.getBody();
        return MatchResult.exactMatch();
    }

    private static ResponseDefinitionBuilder definition(Response response) {
        byte[] body = response.body() == null ? new byte[0] : response.body();
        ResponseDefinitionBuilder definition = aResponse()
                .withStatus(response.statusCode())
                .withStatusMessage(Response.reasonPhrase(response.statusCode()));
        boolean framed = false;
        for (Map.Entry<String, List<String>> header : response.headers().entrySet()) {
            String name = header.getKey();
            if (name.equalsIgnoreCase("Content-Length") || name.equalsIgnoreCase("Transfer-Encoding")) {
                framed = true;
            }
            definition.withHeader(name, header.getValue().toArray(new String[0]));
        }
        if (!framed) {
            definition.withHeader("Content-Length", String.valueOf(body.length));
        }
        return definition.withBody(body);
    }
}
