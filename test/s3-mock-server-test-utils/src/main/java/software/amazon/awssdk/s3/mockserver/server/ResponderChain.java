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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public final class ResponderChain {
    private static final Logger LOG = LogManager.getLogger(ResponderChain.class);

    private final List<MockResponder> responders = new CopyOnWriteArrayList<>();
    private final List<ServedVersion> servedVersions = new CopyOnWriteArrayList<>();
    private final List<String> unmatched = new CopyOnWriteArrayList<>();

    public void add(MockResponder responder) {
        servedVersions.addAll(responder.servedVersions());
        responders.add(responder);
    }

    public Response serve(Request request, CapturedBody body) {
        return serve(request, body, 500);
    }

    public Response serve(Request request, CapturedBody body, int unmatchedStatus) {
        for (MockResponder responder : responders) {
            if (responder.matches(request)) {
                Response response = responder.respond(request, body);
                HeaderOctets.checkResponseHead(response);
                return response;
            }
        }
        String description = request.method() + " " + request.path();
        LOG.warn("No mock responder matched {} — synthesizing {} and flagging for teardown", description,
                unmatchedStatus);
        unmatched.add(description);
        return Response.builder()
                .status(unmatchedStatus)
                .header("Connection", "close")
                .build();
    }

    public List<ServedVersion> servedVersions() {
        return Collections.unmodifiableList(new ArrayList<>(servedVersions));
    }

    public List<String> unmatchedRequests() {
        return Collections.unmodifiableList(new ArrayList<>(unmatched));
    }

    public void clearResponders() {
        responders.clear();
    }

    public void reset() {
        servedVersions.clear();
        responders.clear();
        unmatched.clear();
    }
}
