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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.concurrent.CancellationException;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.ExecutableHttpRequest;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.SdkHttpConfigurationOption;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.http.crt.AwsCrtHttpClient;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.HttpClient;
import software.amazon.awssdk.s3.mockserver.client.LoopbackProxy;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedExchange;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.StoredObject;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.PresignedUrls;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.utils.AttributeMap;

public class PreparedRequestAbortTest extends S3TestBase {

    private static final String KEY = "download-streams/prepared-request-abort";

    private static final StoredObject OBJECT = StoredObject.singlePutCrc32(8 * 1024 * 1024);

    private static final long CRT_READ_BUFFER = 16 * 1024;

    private static final long SETTLE_MILLIS = 30_000;

    static Stream<Arguments> awsCrt() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.AwsCrt.class)
                .arguments();
    }

    static Stream<Arguments> urlConnection() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.UrlConnection.class)
                .arguments();
    }

    static Stream<Arguments> abort_apacheRequestBeforeCall_requestIsNotSent() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.Apache.class)
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource
    void abort_apacheRequestBeforeCall_requestIsNotSent(ClientConfig config) throws Exception {
        ConfiguredClient c = client(config);
        GetMockResponders.register(mockServer(), KEY, OBJECT);
        try (SdkHttpClient http = httpClient(c.value(HttpClientFeature.class))) {
            ExecutableHttpRequest request = http.prepareRequest(get());
            request.abort();
            IOException refused = expectThrows(IOException.class, request::call);
            assertThat(String.valueOf(refused.getMessage())).as(() -> "the aborted request is refused: " + refused)
                    .contains("aborted");
        }
        assertSettledRequestCount(0);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("awsCrt")
    void abort_crtResponseBody_endsTheBody(ClientConfig config) throws Exception {
        ConfiguredClient c = client(config);
        GetMockResponders.register(mockServer(), KEY, OBJECT);
        try (SdkHttpClient http = httpClient(c.value(HttpClientFeature.class))) {
            HttpExecuteResponse response = http.prepareRequest(get()).call();
            AbortableInputStream body = response.responseBody().orElseThrow(AssertionError::new);
            try {
                assertThat(body.read()).as("the first byte is readable").isEqualTo(OBJECT.payload().toByteArray()[0] & 0xFF);
                body.abort();
                expectThrows(CancellationException.class, () -> readAll(body));
            } finally {
                body.close();
            }
        }
        settledGet();
        assertSettledRequestCount(1);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("urlConnection")
    void abort_urlConnectionGetObjectStream_closesTheStream(ClientConfig config) throws Exception {
        S3Client s3 = syncClient(config);
        GetMockResponders.register(mockServer(), KEY, OBJECT);
        ResponseInputStream<GetObjectResponse> stream = s3.getObject(g -> g.bucket(bucket()).key(KEY));
        try {
            assertThat(stream.read()).as("the first byte is readable").isEqualTo(OBJECT.payload().toByteArray()[0] & 0xFF);
            stream.abort();
            expectThrows(IOException.class, () -> readAll(stream));
        } finally {
            stream.close();
        }
        settledGet();
        assertSettledRequestCount(1);
    }

    private HttpExecuteRequest get() throws URISyntaxException {
        URI uri = PresignedUrls.getObject(credentials(), region(), g -> g.bucket(bucket()).key(KEY)).toURI();
        return HttpExecuteRequest.builder()
                .request(SdkHttpRequest.builder().method(SdkHttpMethod.GET).uri(uri).build())
                .build();
    }

    private CapturedExchange settledGet() {
        mockServer().awaitExchangeCount(1, S3Server.Inclusion.SETTLED, SETTLE_MILLIS);
        return mockServer().exchangeMatching(S3RequestFilters.getObject());
    }

    private SdkHttpClient httpClient(HttpClient.Type type) {
        AttributeMap trustAll = AttributeMap.builder().put(SdkHttpConfigurationOption.TRUST_ALL_CERTIFICATES, true).build();
        switch (type) {
            case AWS_CRT:
                return AwsCrtHttpClient.builder()
                        .proxyConfiguration(LoopbackProxy.crt(mockServer().port()))
                        .readBufferSizeInBytes(CRT_READ_BUFFER)
                        .buildWithDefaults(trustAll);
            case URL_CONNECTION:
                return UrlConnectionHttpClient.builder()
                        .proxyConfiguration(LoopbackProxy.urlConnection(mockServer().port()))
                        .buildWithDefaults(trustAll);
            case APACHE:
                return ApacheHttpClient.builder()
                        .proxyConfiguration(LoopbackProxy.apache(mockServer().port()))
                        .buildWithDefaults(trustAll);
            default:
                throw new IllegalArgumentException("not a sync HTTP client this class drives: " + type);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[64 * 1024];
        for (int n = in.read(buffer); n != -1; n = in.read(buffer)) {
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }
}
