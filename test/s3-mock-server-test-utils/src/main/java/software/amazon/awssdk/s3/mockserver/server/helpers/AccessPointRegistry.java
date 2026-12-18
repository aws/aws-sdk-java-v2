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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import software.amazon.awssdk.s3.mockserver.server.MockResponder;
import software.amazon.awssdk.s3.mockserver.server.Request;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3Server;

public final class AccessPointRegistry {

    public static final AccessPointRegistry EMPTY = new AccessPointRegistry(Collections.<AccessPoint>emptyList());

    public static final String NOT_MODELLED_CODE = "MockServerMockRefused";

    private static final String GLOBAL_ENDPOINT_SUFFIX = ".s3.amazonaws.com";
    private static final String US_EAST_1 = "us-east-1";

    private static final String REQUEST_ID = "<RequestId>MOCKSERVERMOCKREQID0</RequestId>"
            + "<HostId>aGVpbWRhbGwtbW9jay1pZC0yLXBsYWNlaG9sZGVy</HostId>";

    private final List<AccessPoint> accessPoints;

    private AccessPointRegistry(List<AccessPoint> accessPoints) {
        this.accessPoints = accessPoints;
    }

    public static AccessPointRegistry of(AccessPoint... accessPoints) {
        List<AccessPoint> list = Collections.unmodifiableList(new ArrayList<>(Arrays.asList(accessPoints)));
        for (int i = 0; i < list.size(); i++) {
            for (int j = i + 1; j < list.size(); j++) {
                AccessPoint a = list.get(i);
                AccessPoint b = list.get(j);
                if (a.alias().equals(b.alias()) || a.name().equals(b.name()) && a.accountId().equals(b.accountId())
                        && a.region().equals(b.region())) {
                    throw new IllegalArgumentException("two access points a request could not tell apart: " + a + ", " + b);
                }
            }
        }
        return new AccessPointRegistry(list);
    }

    public List<AccessPoint> accessPoints() {
        return accessPoints;
    }

    public void registerRefusals(S3Server server) {
        server.enqueueResponder(MockResponder.of(request -> refusal(request) != null,
                (request, body) -> refusal(request)));
    }

    public Response refusalOr(Request request, Supplier<Response> served) {
        Response refused = refusal(request);
        return refused != null ? refused : served.get();
    }

    public static Response notModelled(Request request, String what) {
        return error(400, "HEAD".equalsIgnoreCase(request.method()), "<Code>" + NOT_MODELLED_CODE + "</Code>"
                + "<Message>not modelled by this mock: " + what + "</Message>");
    }

    public String bucket(S3Host host, String name) {
        if (host != null && host.style() == S3Host.Style.ACCESS_POINT) {
            for (AccessPoint accessPoint : accessPoints) {
                if (accessPoint.name().equals(host.bucket()) && accessPoint.accountId().equals(host.accountId())
                        && accessPoint.region().equals(host.region())) {
                    return accessPoint.bucket();
                }
            }
            throw new IllegalArgumentException("no registered access point is addressed by host " + host.host());
        }
        if (name != null && name.endsWith(S3Host.ALIAS_SUFFIX)) {
            for (AccessPoint accessPoint : accessPoints) {
                if (accessPoint.alias().equals(name)) {
                    return accessPoint.bucket();
                }
            }
            throw new IllegalArgumentException("no registered access point has the alias " + name);
        }
        return name;
    }

    public Response refusal(Request request) {
        S3Host host = S3Host.of(request);
        if (host == null || host.style() == S3Host.Style.UNRECOGNIZED) {
            return null;
        }
        boolean head = "HEAD".equalsIgnoreCase(request.method());
        if (host.style() == S3Host.Style.ACCESS_POINT) {
            boolean accountKnown = false;
            AccessPoint inAnotherRegion = null;
            for (AccessPoint accessPoint : accessPoints) {
                if (accessPoint.accountId().equals(host.accountId())) {
                    accountKnown = true;
                    if (accessPoint.name().equals(host.bucket())) {
                        if (accessPoint.region().equals(host.region())) {
                            return null;
                        }
                        inAnotherRegion = accessPoint;
                    }
                }
            }
            if (inAnotherRegion != null) {
                return notModelled(request, "access point " + inAnotherRegion.arn() + " addressed through host "
                        + host.host());
            }
            if (!accountKnown) {
                return error(403, head, "<Code>AccessDenied</Code>"
                        + "<Message>Could not access through this access point</Message>");
            }
            return error(404, head, "<Code>NoSuchAccessPoint</Code>"
                    + "<Message>The specified accesspoint does not exist</Message>"
                    + "<AccessPointName>" + host.bucket() + "</AccessPointName>");
        }
        String name = host.style() == S3Host.Style.VIRTUAL_HOSTED ? host.bucket() : firstPathSegment(request);
        if (name == null || !name.endsWith(S3Host.ALIAS_SUFFIX)) {
            return null;
        }
        AccessPoint accessPoint = null;
        for (AccessPoint candidate : accessPoints) {
            if (candidate.alias().equals(name)) {
                accessPoint = candidate;
            }
        }
        if (accessPoint == null) {
            return notModelled(request, "the alias " + name + ", which no registered access point has");
        }
        boolean global = isGlobalEndpoint(host);
        if (accessPoint.region().equals(host.region()) && !global) {
            return null;
        }
        if (global && US_EAST_1.equals(accessPoint.region()) && host.style() == S3Host.Style.VIRTUAL_HOSTED) {
            return null;
        }
        boolean captured = host.style() == S3Host.Style.VIRTUAL_HOSTED && host.region() != null && !global;
        if (!captured) {
            return notModelled(request, "the alias " + name + " of an access point in " + accessPoint.region()
                    + " addressed through host " + host.host());
        }
        Response.ResponseBuilder builder = S3ServiceHeader.apply(Response.builder()).status(301)
                .header("x-amz-bucket-region", accessPoint.region());
        if (head) {
            return builder.build();
        }
        return builder.header("Content-Type", "application/xml")
                .body("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Error><Code>PermanentRedirect</Code>"
                        + "<Message>The bucket you are attempting to access must be addressed using the "
                        + "specified endpoint. Please send all future requests to this endpoint.</Message>"
                        + "<Endpoint>" + accessPoint.alias() + redirectHostSuffix(accessPoint.region())
                        + "</Endpoint>"
                        + "<Bucket>" + accessPoint.alias() + "</Bucket>" + REQUEST_ID + "</Error>")
                .build();
    }

    private static String redirectHostSuffix(String region) {
        return US_EAST_1.equals(region) ? GLOBAL_ENDPOINT_SUFFIX : ".s3-" + region + ".amazonaws.com";
    }

    public static String accessPointAddressedBy(Request request) {
        S3Host host = S3Host.of(request);
        if (host == null || host.style() == S3Host.Style.UNRECOGNIZED) {
            return null;
        }
        if (host.style() == S3Host.Style.ACCESS_POINT) {
            return "host " + host.host();
        }
        String name = host.style() == S3Host.Style.VIRTUAL_HOSTED ? host.bucket() : firstPathSegment(request);
        return name != null && name.endsWith(S3Host.ALIAS_SUFFIX) ? name + " through host " + host.host() : null;
    }

    private static boolean isGlobalEndpoint(S3Host host) {
        return host.host().equals(GLOBAL_ENDPOINT_SUFFIX.substring(1)) || host.host().endsWith(GLOBAL_ENDPOINT_SUFFIX);
    }

    private static String firstPathSegment(Request request) {
        String path = request.path();
        int q = path.indexOf('?');
        String noQuery = q < 0 ? path : path.substring(0, q);
        String segment = noQuery.startsWith("/") ? noQuery.substring(1) : noQuery;
        int slash = segment.indexOf('/');
        segment = slash < 0 ? segment : segment.substring(0, slash);
        return segment.isEmpty() ? null : segment;
    }

    private static Response error(int status, boolean head, String codeAndMessage) {
        Response.ResponseBuilder builder = S3ServiceHeader.apply(Response.builder()).status(status);
        if (head) {
            return builder.build();
        }
        return builder.header("Content-Type", "application/xml")
                .body("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Error>" + codeAndMessage + REQUEST_ID + "</Error>")
                .build();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        return accessPoints.equals(((AccessPointRegistry) o).accessPoints);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(accessPoints);
    }

    @Override
    public String toString() {
        return "AccessPointRegistry[accessPoints=" + accessPoints + "]";
    }
}
