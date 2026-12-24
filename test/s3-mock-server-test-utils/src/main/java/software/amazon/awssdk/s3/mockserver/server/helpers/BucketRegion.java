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

package software.amazon.awssdk.s3.mockserver.server.helpers;

import software.amazon.awssdk.s3.mockserver.server.MockResponder;
import software.amazon.awssdk.s3.mockserver.server.Request;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3Server;

public final class BucketRegion {

    private static final String US_EAST_1 = "us-east-1";
    private static final String GLOBAL_ENDPOINT_SUFFIX = ".s3.amazonaws.com";
    private static final String REQUEST_ID = "<RequestId>MOCKSERVERMOCKREQID0</RequestId>"
            + "<HostId>aGVpbWRhbGwtbW9jay1pZC0yLXBsYWNlaG9sZGVy</HostId>";

    private final String bucket;
    private final String region;

    private BucketRegion(String bucket, String region) {
        this.bucket = bucket;
        this.region = region;
    }

    public static BucketRegion of(String bucket, String region) {
        return new BucketRegion(bucket, region);
    }

    public String bucket() {
        return bucket;
    }

    public String region() {
        return region;
    }

    public String redirectHost() {
        return bucket + ".s3-" + region + ".amazonaws.com";
    }

    public void register(S3Server server) {
        server.enqueueResponder(MockResponder.of(request -> refusal(request) != null,
                (request, body) -> refusal(request)));
    }

    public Response refusal(Request request) {
        S3Host host = S3Host.of(request);
        if (host == null) {
            return null;
        }
        if (host.style() == S3Host.Style.PATH_STYLE) {
            if (!bucket.equals(firstSegment(path(request))) || home(host, false)) {
                return null;
            }
            return AccessPointRegistry.notModelled(request, "path-style addressing of " + bucket
                    + " through host " + host.host());
        }
        if (host.style() != S3Host.Style.VIRTUAL_HOSTED || !bucket.equals(host.bucket())) {
            return null;
        }
        boolean global = host.host().endsWith(GLOBAL_ENDPOINT_SUFFIX);
        if (home(host, global)) {
            return null;
        }
        boolean dashForm = host.host().startsWith(bucket + ".s3-");
        if (host.fips() || host.dualstack() || host.region() == null || dashForm) {
            return AccessPointRegistry.notModelled(request, "the bucket " + bucket + " of " + region
                    + " addressed through host " + host.host());
        }
        boolean head = "HEAD".equalsIgnoreCase(request.method());
        Response.ResponseBuilder builder = S3ServiceHeader.apply(Response.builder())
                .header("Content-Type", "application/xml")
                .header("x-amz-bucket-region", region);
        if (global) {
            builder.status(307).header("Location", "https://" + redirectHost() + path(request));
            return head ? builder.build() : builder.body(error("TemporaryRedirect",
                    "Please re-send this request to the specified temporary endpoint. Continue to use the original "
                            + "request endpoint for future requests.")).build();
        }
        builder.status(301);
        return head ? builder.build() : builder.body(error("PermanentRedirect",
                "The bucket you are attempting to access must be addressed using the specified endpoint. Please send "
                        + "all future requests to this endpoint.")).build();
    }

    private String error(String code, String message) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Error><Code>" + code + "</Code><Message>" + message
                + "</Message><Bucket>" + bucket + "</Bucket><Endpoint>" + endpoint() + "</Endpoint>" + REQUEST_ID
                + "</Error>";
    }

    private String endpoint() {
        return US_EAST_1.equals(region) ? "s3.amazonaws.com" : redirectHost();
    }

    private boolean home(S3Host host, boolean global) {
        return global || host.region() == null ? US_EAST_1.equals(region) && global
                : region.equals(host.region());
    }

    private static String firstSegment(String path) {
        String withoutQuery = path.indexOf('?') < 0 ? path : path.substring(0, path.indexOf('?'));
        String rest = withoutQuery.startsWith("/") ? withoutQuery.substring(1) : withoutQuery;
        int slash = rest.indexOf('/');
        return slash < 0 ? rest : rest.substring(0, slash);
    }

    private static String path(Request request) {
        return request.path();
    }

    @Override
    public String toString() {
        return "BucketRegion[bucket=" + bucket + ", region=" + region + "]";
    }
}
