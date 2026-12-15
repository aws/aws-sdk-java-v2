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
import com.github.tomakehurst.wiremock.common.InputStreamSource;
import com.github.tomakehurst.wiremock.extension.Parameters;
import com.github.tomakehurst.wiremock.extension.ResponseTransformer;
import com.github.tomakehurst.wiremock.http.HttpHeader;
import com.github.tomakehurst.wiremock.http.HttpHeaders;
import com.github.tomakehurst.wiremock.http.Request;
import com.github.tomakehurst.wiremock.http.Response;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import software.amazon.awssdk.s3.mockserver.helpers.CaseInsensitiveMap;
import software.amazon.awssdk.s3.mockserver.helpers.CaseInsensitiveTreeMap;

public final class ResponseProgressRecorder extends ResponseTransformer {

    public static final String NAME = "mockserver-response-progress";

    private final MockS3 owner;

    ResponseProgressRecorder(MockS3 owner) {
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
    public Response transform(Request request, Response response, FileSource files, Parameters parameters) {
        Object handle = JettyRequestListener.handleOf(request);
        if (!(handle instanceof MockExchange)) {
            owner.fault("no listened exchange for the response to " + request.getMethod() + " " + request.getUrl());
            return response;
        }
        MockExchange exchange = (MockExchange) handle;
        CaseInsensitiveMap<List<String>> recorded = new CaseInsensitiveTreeMap<>();
        List<HttpHeader> sent = new ArrayList<>();
        long declaredLength = -1;
        for (HttpHeader h : response.getHeaders().all()) {
            String name = h.key();
            if (name.equalsIgnoreCase("Matched-Stub-Id") || name.equalsIgnoreCase("Matched-Stub-Name")) {
                continue;
            }
            recorded.computeIfAbsent(name, k -> new ArrayList<>()).addAll(h.values());
            if (!name.equalsIgnoreCase("Connection") && !name.equalsIgnoreCase("Keep-Alive")) {
                sent.add(h);
            }
            if (name.equalsIgnoreCase("Content-Length")) {
                try {
                    declaredLength = Long.parseLong(h.firstValue().trim());
                } catch (NumberFormatException e) {
                    owner.fault(exchange, "the response to " + exchange.describe() + " declares Content-Length \""
                            + h.firstValue() + "\"");
                }
            }
        }
        sent.add(new HttpHeader("Connection", "close"));
        String reason = response.getStatusMessage() != null ? response.getStatusMessage()
                : software.amazon.awssdk.s3.mockserver.server.Response.reasonPhrase(response.getStatus());
        exchange.responseHead(response.getStatus(), reason, recorded);
        boolean bodiless = "HEAD".equals(request.getMethod().getName())
                || response.getStatus() / 100 == 1 || response.getStatus() == 204 || response.getStatus() == 304
                || declaredLength == 0;
        if (bodiless) {
            exchange.responseComplete();
        }
        return Response.Builder.like(response).but()
                .headers(new HttpHeaders(sent))
                .body(new LiveBodySource(response, exchange, declaredLength, bodiless, owner))
                .build();
    }

    static final class LiveBodySource implements InputStreamSource {
        private final Response original;
        private final MockExchange exchange;
        private final long declaredLength;
        private final boolean bodiless;
        private final MockS3 owner;
        private int calls;

        LiveBodySource(Response original, MockExchange exchange, long declaredLength, boolean bodiless, MockS3 owner) {
            this.original = original;
            this.exchange = exchange;
            this.declaredLength = declaredLength;
            this.bodiless = bodiless;
            this.owner = owner;
        }

        @Override
        public synchronized InputStream getStream() {
            calls++;
            if (calls == 1) {
                return new ByteArrayInputStream(new byte[0]);
            }
            if (calls > 2) {
                owner.fault(exchange, "WireMock asked for the response body of " + exchange.describe() + " " + calls
                        + " times; the recorder relies on exactly two (journal, then write)");
                return new ByteArrayInputStream(new byte[0]);
            }
            exchange.responseBodyOpened();
            InputStream body = original.getBodyStream();
            return new LiveStream(body == null ? new ByteArrayInputStream(new byte[0]) : body, exchange,
                    declaredLength, bodiless);
        }
    }

    static final class LiveStream extends InputStream {
        private final InputStream in;
        private final MockExchange exchange;
        private final long declaredLength;
        private long handed;
        private boolean ended;

        LiveStream(InputStream in, MockExchange exchange, long declaredLength, boolean bodiless) {
            this.in = in;
            this.exchange = exchange;
            this.declaredLength = declaredLength;
            this.ended = bodiless;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (ended) {
                return -1;
            }
            int n = in.read(b, off, len);
            if (n < 0) {
                ended = true;
                if (declaredLength >= 0 && handed < declaredLength) {
                    exchange.responseEndedShort(handed, declaredLength);
                } else {
                    exchange.responseComplete();
                }
                return -1;
            }
            exchange.responseContent(b, off, n);
            handed += n;
            if (declaredLength >= 0 && handed >= declaredLength) {
                ended = true;
                exchange.responseComplete();
            }
            return n;
        }

        @Override
        public void close() throws IOException {
            try {
                in.close();
            } finally {
                if (!ended) {
                    ended = true;
                    exchange.responseTruncated();
                }
            }
        }
    }
}
