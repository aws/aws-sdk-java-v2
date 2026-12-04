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

package software.amazon.awssdk.s3.mockserver.server.wiremock;

import com.github.tomakehurst.wiremock.common.FileSource;
import com.github.tomakehurst.wiremock.extension.Parameters;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformer;
import com.github.tomakehurst.wiremock.http.HttpHeader;
import com.github.tomakehurst.wiremock.http.HttpHeaders;
import com.github.tomakehurst.wiremock.http.Request;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import software.amazon.awssdk.s3.mockserver.helpers.CaseInsensitiveMap;
import software.amazon.awssdk.s3.mockserver.helpers.CaseInsensitiveTreeMap;
import software.amazon.awssdk.s3.mockserver.server.CapturedBody;
import software.amazon.awssdk.s3.mockserver.server.ChunkedCapturingInputStream;
import software.amazon.awssdk.s3.mockserver.server.ResponderChain;

public final class S3ResponderTransformer extends ResponseDefinitionTransformer {

    public static final String NAME = "mockserver-s3-responders";

    static final String MARKER_HEADER = "X-MockServer-S3-Responders";

    static final int UNMATCHED_STATUS = 501;

    private final ResponderChain chain;
    private final int captureCap;
    private final MockS3 owner;

    S3ResponderTransformer(ResponderChain chain, int captureCap, MockS3 owner) {
        this.chain = chain;
        this.captureCap = captureCap;
        this.owner = owner;
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public boolean applyGlobally() {
        return true;
    }

    @Override
    public ResponseDefinition transform(Request request, ResponseDefinition definition, FileSource files,
                                        Parameters parameters) {
        byte[] body = request.getBody() == null ? new byte[0] : request.getBody();
        Object handle = JettyRequestListener.handleOf(request);
        MockExchange exchange = handle instanceof MockExchange ? (MockExchange) handle : null;
        checkBodyLength(request, exchange, body);
        HttpHeaders definitionHeaders = definition.getHeaders();
        if (definitionHeaders == null || !definitionHeaders.getHeader(MARKER_HEADER).isPresent()) {
            return definition;
        }
        if (exchange != null) {
            exchange.bodyDecodedByTransformer();
        }
        CapturedBody captured;
        try {
            captured = capturedBody(request, body);
        } catch (IOException e) {
            fault(exchange, "the body of " + request.getMethod() + " " + request.getUrl() + " could not be decoded: "
                    + e.getMessage());
            return answer(software.amazon.awssdk.s3.mockserver.server.Response.builder().status(500).build());
        }
        return answer(chain.serve(toRequest(request), captured, UNMATCHED_STATUS));
    }

    private void checkBodyLength(Request request, MockExchange exchange, byte[] body) {
        if (exchange == null) {
            owner.fault("no listened exchange for " + request.getMethod() + " " + request.getUrl());
        } else if (exchange.requestBodyLength() != body.length) {
            owner.fault(exchange, "the listener saw " + exchange.requestBodyLength() + " body bytes of "
                    + request.getMethod() + " " + request.getUrl() + " where WireMock read " + body.length);
        }
    }

    private void fault(MockExchange exchange, String description) {
        if (exchange == null) {
            owner.fault(description);
        } else {
            owner.fault(exchange, description);
        }
    }

    static software.amazon.awssdk.s3.mockserver.server.Request toRequest(Request request) {
        CaseInsensitiveMap<List<String>> headers = new CaseInsensitiveTreeMap<>();
        for (HttpHeader h : request.getHeaders().all()) {
            if (h.key().equalsIgnoreCase("Proxy-Connection")) {
                continue;
            }
            headers.computeIfAbsent(h.key(), k -> new ArrayList<>()).addAll(h.values());
        }
        return software.amazon.awssdk.s3.mockserver.server.Request.builder()
                .method(request.getMethod().getName())
                .path(request.getUrl())
                .headers(headers)
                .build();
    }

    private CapturedBody capturedBody(Request request, byte[] body) throws IOException {
        byte[] prefix = body.length <= captureCap ? body : Arrays.copyOf(body, captureCap);
        if (!awsChunked(request)) {
            return CapturedBody.of(prefix, body.length, Collections.<String, List<String>>emptyMap());
        }
        ChunkedCapturingInputStream decoder = new ChunkedCapturingInputStream(new ByteArrayInputStream(body), 0);
        byte[] sink = new byte[16384];
        while (decoder.read(sink, 0, sink.length) >= 0) {
            continue;
        }
        Map<String, List<String>> trailers = decoder.trailers();
        return CapturedBody.of(prefix, decoder.fullBodyLength(), trailers);
    }

    private static boolean awsChunked(Request request) {
        HttpHeader encoding = request.getHeaders().getHeader("Content-Encoding");
        if (!encoding.isPresent()) {
            return false;
        }
        for (String v : encoding.values()) {
            if (v.toLowerCase(Locale.ROOT).contains("aws-chunked")) {
                return true;
            }
        }
        return false;
    }

    private static ResponseDefinition answer(software.amazon.awssdk.s3.mockserver.server.Response response) {
        byte[] body = response.body() == null ? new byte[0] : response.body();
        List<HttpHeader> headers = new ArrayList<>();
        boolean framed = false;
        for (Map.Entry<String, List<String>> e : response.headers().entrySet()) {
            if (e.getKey().equalsIgnoreCase("Content-Length") || e.getKey().equalsIgnoreCase("Transfer-Encoding")) {
                framed = true;
            }
            headers.add(new HttpHeader(e.getKey(), e.getValue()));
        }
        if (!framed) {
            headers.add(new HttpHeader("Content-Length", String.valueOf(body.length)));
        }
        return new com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder()
                .withStatus(response.statusCode())
                .withStatusMessage(software.amazon.awssdk.s3.mockserver.server.Response.reasonPhrase(response.statusCode()))
                .withHeaders(new HttpHeaders(headers))
                .withBody(body)
                .build();
    }
}
