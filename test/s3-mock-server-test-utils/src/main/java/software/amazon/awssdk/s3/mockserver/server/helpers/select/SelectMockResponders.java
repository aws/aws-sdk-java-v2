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

package software.amazon.awssdk.s3.mockserver.server.helpers.select;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import software.amazon.awssdk.eventstream.HeaderValue;
import software.amazon.awssdk.eventstream.Message;
import software.amazon.awssdk.s3.mockserver.server.MockResponder;
import software.amazon.awssdk.s3.mockserver.server.Request;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.server.helpers.S3ServiceHeader;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetMockResponders;

public final class SelectMockResponders {

    private SelectMockResponders() {
    }

    public static void register(S3Server server, String key, String requestId, List<String> records) {
        server.enqueueResponder(MockResponder.of(
                request -> isSelect(request) && GetMockResponders.matchesKey(request, key),
                (request, body) -> S3ServiceHeader.apply(Response.builder())
                        .status(200)
                        .header("x-amz-request-id", requestId)
                        .header("Content-Type", "application/octet-stream")
                        .body(eventStream(records))
                        .build()));
    }

    public static boolean isSelect(Request request) {
        return "POST".equals(request.method()) && request.path().contains("select-type=2");
    }

    public static byte[] eventStream(List<String> records) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String record : records) {
            Map<String, HeaderValue> headers = new LinkedHashMap<>();
            headers.put(":message-type", HeaderValue.fromString("event"));
            headers.put(":event-type", HeaderValue.fromString("Records"));
            headers.put(":content-type", HeaderValue.fromString("application/octet-stream"));
            new Message(headers, record.getBytes(StandardCharsets.UTF_8)).encode(out);
        }
        Map<String, HeaderValue> end = new LinkedHashMap<>();
        end.put(":message-type", HeaderValue.fromString("event"));
        end.put(":event-type", HeaderValue.fromString("End"));
        new Message(end, new byte[0]).encode(out);
        return out.toByteArray();
    }
}
