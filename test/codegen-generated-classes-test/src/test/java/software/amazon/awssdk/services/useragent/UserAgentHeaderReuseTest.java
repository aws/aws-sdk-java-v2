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

package software.amazon.awssdk.services.useragent;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.SdkPlugin;
import software.amazon.awssdk.core.client.config.SdkAdvancedClientOption;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.protocolrestjson.ProtocolRestJsonAsyncClient;
import software.amazon.awssdk.services.protocolrestjson.ProtocolRestJsonClient;
import software.amazon.awssdk.testutils.service.http.MockAsyncHttpClient;
import software.amazon.awssdk.testutils.service.http.MockSyncHttpClient;
import software.amazon.awssdk.utils.StringInputStream;

/**
 * Checks that a client reuses its {@code User-Agent} header value across calls, including calls that carry the same
 * api name, and that a request-level plugin that changes the user agent gets its own value without displacing the
 * client's.
 */
class UserAgentHeaderReuseTest {
    private static final int CALLS = 4;
    private static final StaticCredentialsProvider CREDENTIALS_PROVIDER =
        StaticCredentialsProvider.create(AwsBasicCredentials.create("akid", "skid"));
    private static final SdkPlugin SUFFIX_PLUGIN =
        config -> config.overrideConfiguration(o -> o.putAdvancedOption(SdkAdvancedClientOption.USER_AGENT_SUFFIX,
                                                                        "plugin-suffix"));

    private MockSyncHttpClient mockHttpClient;
    private MockAsyncHttpClient mockAsyncHttpClient;
    private ProtocolRestJsonClient client;
    private ProtocolRestJsonAsyncClient asyncClient;

    @BeforeEach
    void setup() {
        mockHttpClient = new MockSyncHttpClient();
        mockHttpClient.stubResponses(responses());
        mockAsyncHttpClient = new MockAsyncHttpClient();
        mockAsyncHttpClient.stubResponses(responses());
        client = ProtocolRestJsonClient.builder()
                                       .region(Region.US_WEST_2)
                                       .credentialsProvider(CREDENTIALS_PROVIDER)
                                       .httpClient(mockHttpClient)
                                       .build();
        asyncClient = ProtocolRestJsonAsyncClient.builder()
                                                 .region(Region.US_WEST_2)
                                                 .credentialsProvider(CREDENTIALS_PROVIDER)
                                                 .httpClient(mockAsyncHttpClient)
                                                 .build();
    }

    @AfterEach
    void tearDown() {
        client.close();
        asyncClient.close();
    }

    @Test
    void syncClient_consecutiveCalls_reuseUserAgentValue() {
        client.allTypes(r -> {});
        client.allTypes(r -> {});
        client.allTypes(r -> {});

        List<String> userAgents = userAgents(mockHttpClient.getRequests());
        assertThat(userAgents).hasSize(3);
        assertThat(userAgents.get(0)).startsWith("aws-sdk-java/");
        assertThat(userAgents.get(1)).isSameAs(userAgents.get(0));
        assertThat(userAgents.get(2)).isSameAs(userAgents.get(0));
    }

    @Test
    void asyncClient_consecutiveCalls_reuseUserAgentValue() {
        asyncClient.allTypes(r -> {}).join();
        asyncClient.allTypes(r -> {}).join();
        asyncClient.allTypes(r -> {}).join();

        List<String> userAgents = userAgents(mockAsyncHttpClient.getRequests());
        assertThat(userAgents).hasSize(3);
        assertThat(userAgents.get(0)).startsWith("aws-sdk-java/");
        assertThat(userAgents.get(1)).isSameAs(userAgents.get(0));
        assertThat(userAgents.get(2)).isSameAs(userAgents.get(0));
    }

    @Test
    void syncClient_consecutiveCallsWithSameApiName_reuseUserAgentValue() {
        client.allTypes(r -> r.overrideConfiguration(o -> o.addApiName(a -> a.name("hll").version("ddb-enh"))));
        client.allTypes(r -> r.overrideConfiguration(o -> o.addApiName(a -> a.name("hll").version("ddb-enh"))));
        client.allTypes(r -> {});

        List<String> userAgents = userAgents(mockHttpClient.getRequests());
        assertThat(userAgents).hasSize(3);
        assertThat(userAgents.get(0)).endsWith(" hll/ddb-enh");
        assertThat(userAgents.get(1)).isSameAs(userAgents.get(0));
        assertThat(userAgents.get(0)).isEqualTo(userAgents.get(2) + " hll/ddb-enh");
    }

    @Test
    void asyncClient_consecutiveCallsWithSameApiName_reuseUserAgentValue() {
        asyncClient.allTypes(r -> r.overrideConfiguration(o -> o.addApiName(a -> a.name("hll").version("ddb-enh"))))
                   .join();
        asyncClient.allTypes(r -> r.overrideConfiguration(o -> o.addApiName(a -> a.name("hll").version("ddb-enh"))))
                   .join();

        List<String> userAgents = userAgents(mockAsyncHttpClient.getRequests());
        assertThat(userAgents).hasSize(2);
        assertThat(userAgents.get(0)).endsWith(" hll/ddb-enh");
        assertThat(userAgents.get(1)).isSameAs(userAgents.get(0));
    }

    @Test
    void syncClient_requestWithPlugin_getsItsOwnUserAgentAndClientValueIsKept() {
        client.allTypes(r -> {});
        client.allTypes(r -> {});
        client.allTypes(r -> r.overrideConfiguration(o -> o.addPlugin(SUFFIX_PLUGIN)));
        client.allTypes(r -> {});

        assertPluginCallGotOwnValueAndClientValueWasKept(userAgents(mockHttpClient.getRequests()));
    }

    @Test
    void asyncClient_requestWithPlugin_getsItsOwnUserAgentAndClientValueIsKept() {
        asyncClient.allTypes(r -> {}).join();
        asyncClient.allTypes(r -> {}).join();
        asyncClient.allTypes(r -> r.overrideConfiguration(o -> o.addPlugin(SUFFIX_PLUGIN))).join();
        asyncClient.allTypes(r -> {}).join();

        assertPluginCallGotOwnValueAndClientValueWasKept(userAgents(mockAsyncHttpClient.getRequests()));
    }

    @Test
    void syncClient_firstRequestWithPlugin_doesNotKeepClientCallsFromReusingTheirValue() {
        client.allTypes(r -> r.overrideConfiguration(o -> o.addPlugin(SUFFIX_PLUGIN)));
        client.allTypes(r -> {});
        client.allTypes(r -> {});
        client.allTypes(r -> {});

        List<String> userAgents = userAgents(mockHttpClient.getRequests());
        assertThat(userAgents).hasSize(4);
        assertThat(userAgents.get(0)).isEqualTo(userAgents.get(1) + " plugin-suffix");
        assertThat(userAgents.get(3)).isSameAs(userAgents.get(2));
    }

    private static void assertPluginCallGotOwnValueAndClientValueWasKept(List<String> userAgents) {
        assertThat(userAgents).hasSize(4);
        assertThat(userAgents.get(0)).doesNotEndWith("plugin-suffix");
        assertThat(userAgents.get(1)).isSameAs(userAgents.get(0));
        assertThat(userAgents.get(2)).isEqualTo(userAgents.get(0) + " plugin-suffix");
        assertThat(userAgents.get(3)).isSameAs(userAgents.get(0));
    }

    private static List<String> userAgents(List<SdkHttpRequest> requests) {
        return requests.stream()
                       .map(r -> {
                           List<String> values = r.headers().get("User-Agent");
                           assertThat(values).hasSize(1);
                           return values.get(0);
                       })
                       .collect(Collectors.toList());
    }

    private static HttpExecuteResponse[] responses() {
        return IntStream.range(0, CALLS)
                        .mapToObj(i -> HttpExecuteResponse.builder()
                                                          .response(SdkHttpResponse.builder().statusCode(200).build())
                                                          .responseBody(AbortableInputStream.create(
                                                              new StringInputStream("{}")))
                                                          .build())
                        .toArray(HttpExecuteResponse[]::new);
    }
}
