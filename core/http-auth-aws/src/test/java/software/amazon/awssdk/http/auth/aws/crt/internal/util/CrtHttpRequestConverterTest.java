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

package software.amazon.awssdk.http.auth.aws.crt.internal.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static software.amazon.awssdk.http.auth.aws.crt.internal.util.CrtHttpRequestConverter.toCrtStream;
import static software.amazon.awssdk.http.auth.aws.crt.internal.util.CrtHttpRequestConverter.toRequest;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.crt.http.HttpHeader;
import software.amazon.awssdk.crt.http.HttpRequest;
import software.amazon.awssdk.crt.http.HttpRequestBodyStream;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.utils.BinaryUtils;

public class CrtHttpRequestConverterTest {

    @Test
    public void request_withHeaders_isConvertedToCrtFormat() {
        String data = "data";
        SdkHttpRequest request = SdkHttpFullRequest.builder()
                                                   .method(SdkHttpMethod.POST)
                                                   .putHeader("x-amz-archive-description", "test  test")
                                                   .putHeader("Host", "demo.us-east-1.amazonaws.com")
                                                   .encodedPath("/")
                                                   .uri(URI.create("https://demo.us-east-1.amazonaws.com"))
                                                   .build();
        ContentStreamProvider payload = () -> new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8));

        HttpRequest crtHttpRequest = toRequest(request, payload);

        assertThat(crtHttpRequest.getMethod()).isEqualTo("POST");
        assertThat(crtHttpRequest.getEncodedPath()).isEqualTo("/");

        List<HttpHeader> headers = crtHttpRequest.getHeaders();
        HttpHeader[] headersAsArray = crtHttpRequest.getHeadersAsArray();
        assertThat(headers.size()).isEqualTo(2);
        assertThat(headersAsArray.length).isEqualTo(2);
        assertThat(headers.get(0).getName()).isEqualTo("Host");
        assertThat(headers.get(0).getValue()).isEqualTo("demo.us-east-1.amazonaws.com");
        assertThat(headersAsArray[1].getName()).isEqualTo("x-amz-archive-description");
        assertThat(headersAsArray[1].getValue()).isEqualTo("test  test");

        assertStream(data, crtHttpRequest.getBodyStream());
        assertHttpRequestSame(request, crtHttpRequest);
    }

    @Test
    public void request_withQueryParams_isConvertedToCrtFormat() {
        SdkHttpRequest request = SdkHttpFullRequest.builder()
                                                   .method(SdkHttpMethod.GET)
                                                   .putRawQueryParameter("param1", "value1")
                                                   .putRawQueryParameter("param2", Arrays.asList("value2-1", "value2-2"))
                                                   .putHeader("Host", "demo.us-east-1.amazonaws.com")
                                                   .encodedPath("/path")
                                                   .uri(URI.create("https://demo.us-east-1.amazonaws.com"))
                                                   .build();
        HttpRequest crtHttpRequest = toRequest(request, (ContentStreamProvider) null);
        assertThat(crtHttpRequest.getMethod()).isEqualTo("GET");
        assertThat(crtHttpRequest.getEncodedPath()).isEqualTo("/path?param1=value1&param2=value2-1&param2=value2-2");
        assertHttpRequestSame(request, crtHttpRequest);
    }

    @Test
    public void request_withEmptyPath_isConvertedToCrtFormat() {
        SdkHttpFullRequest request = SdkHttpFullRequest.builder()
                                                       .method(SdkHttpMethod.GET)
                                                       .putHeader("Host", "demo.us-east-1.amazonaws.com")
                                                       .encodedPath("")
                                                       .uri(URI.create("https://demo.us-east-1.amazonaws.com"))
                                                       .build();
        HttpRequest crtHttpRequest = toRequest(request, (ContentStreamProvider) null);
        assertThat(crtHttpRequest.getEncodedPath()).isEqualTo("/");
        assertHttpRequestSame(request, crtHttpRequest);
    }

    @Test
    public void request_byteArray_isConvertedToCrtStream() {
        byte[] data = new byte[144];
        Arrays.fill(data, (byte) 0x2A);

        HttpRequestBodyStream crtStream = toCrtStream(data);

        ByteBuffer byteBuffer = ByteBuffer.wrap(new byte[16 * 1024]);
        crtStream.sendRequestBody(byteBuffer);
        byteBuffer.flip();

        String result = new String(BinaryUtils.copyBytesFrom(byteBuffer), StandardCharsets.UTF_8);
        assertThat(result.length()).isEqualTo(144);
        assertThat(result).containsPattern("^\\*+$");
    }

    @Test
    public void toRequest_withVariousQueryForms_parsesQueryParameters() {
        Map<String, List<String>> params = convertQuery("%41&a=1&b=&c&a=2&x=1=2&d=%2F&&e=3&");

        assertThat(params).hasSize(8);
        assertThat(params).containsEntry("a", Arrays.asList("1", "2"));
        assertThat(params).containsEntry("b", Collections.singletonList(""));
        assertThat(params).containsEntry("c", Collections.singletonList(null));
        assertThat(params).containsEntry("x", Collections.singletonList("1=2"));
        assertThat(params).containsEntry("d", Collections.singletonList("/"));
        assertThat(params).containsEntry("", Collections.singletonList(null));
        assertThat(params).containsEntry("e", Collections.singletonList("3"));
        assertThat(params).containsEntry("%41", Collections.singletonList(null));
    }

    @Test
    public void toRequest_withValuelessParamsAndNoLaterAssign_returnsNullValues() {
        Map<String, List<String>> params = convertQuery("a&b");

        assertThat(params).hasSize(2);
        assertThat(params).containsEntry("a", Collections.singletonList(null));
        assertThat(params).containsEntry("b", Collections.singletonList(null));
    }

    @Test
    public void toRequest_withManyQueryParams_completesInLinearTime() {
        int count = 300_000;
        StringBuilder query = new StringBuilder();
        for (int i = 0; i < count; i++) {
            query.append(i == 0 ? "" : "&").append('k').append(i).append('=').append(i);
        }
        String queryString = query.toString();

        Map<String, List<String>> params =
            assertTimeoutPreemptively(Duration.ofSeconds(10), () -> convertQuery(queryString));

        assertThat(params).hasSize(count);
        assertThat(params).containsEntry("k0", Collections.singletonList("0"));
        assertThat(params).containsEntry("k" + (count - 1), Collections.singletonList(String.valueOf(count - 1)));
    }

    @Test
    public void toRequest_withManyValuelessQueryParams_completesInLinearTime() {
        int count = 300_000;
        StringBuilder query = new StringBuilder();
        for (int i = 0; i < count; i++) {
            query.append('k').append(i).append('&');
        }
        query.append("z=1");
        String queryString = query.toString();

        Map<String, List<String>> params =
            assertTimeoutPreemptively(Duration.ofSeconds(10), () -> convertQuery(queryString));

        assertThat(params).hasSize(count + 1);
        assertThat(params).containsEntry("k0", Collections.singletonList(null));
        assertThat(params).containsEntry("z", Collections.singletonList("1"));
    }

    private static Map<String, List<String>> convertQuery(String query) {
        SdkHttpRequest request = SdkHttpFullRequest.builder()
                                                   .method(SdkHttpMethod.GET)
                                                   .putHeader("Host", "demo.us-east-1.amazonaws.com")
                                                   .encodedPath("/path")
                                                   .uri(URI.create("https://demo.us-east-1.amazonaws.com"))
                                                   .build();
        HttpHeader[] headers = {new HttpHeader("Host", "demo.us-east-1.amazonaws.com")};
        HttpRequest crtRequest = new HttpRequest("GET", "/path?" + query, headers, null);
        return toRequest(request, crtRequest).rawQueryParameters();
    }

    private void assertHttpRequestSame(SdkHttpRequest originalRequest, HttpRequest crtRequest) {
        SdkHttpRequest sdkRequest = toRequest(originalRequest, crtRequest);

        assertThat(sdkRequest.method()).isEqualTo(originalRequest.method());
        assertThat(sdkRequest.protocol()).isEqualTo(originalRequest.protocol());
        assertThat(sdkRequest.host()).isEqualTo(originalRequest.host());
        assertThat(sdkRequest.encodedPath()).isEqualTo(originalRequest.encodedPath());
        assertThat(sdkRequest.headers()).isEqualTo(originalRequest.headers());
        assertThat(sdkRequest.rawQueryParameters()).isEqualTo(originalRequest.rawQueryParameters());
    }

    private void assertStream(String expectedData, HttpRequestBodyStream crtStream) {
        ByteBuffer byteBuffer = ByteBuffer.wrap(new byte[16 * 1024]);
        crtStream.sendRequestBody(byteBuffer);
        byteBuffer.flip();

        String result = new String(BinaryUtils.copyBytesFrom(byteBuffer), StandardCharsets.UTF_8);
        assertThat(result.length()).isEqualTo(expectedData.length());
        assertThat(result).isEqualTo(expectedData);
    }

}
