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

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import software.amazon.awssdk.s3.mockserver.server.MockResponder;
import software.amazon.awssdk.s3.mockserver.server.Request;
import software.amazon.awssdk.s3.mockserver.server.Response;
import software.amazon.awssdk.s3.mockserver.server.S3Server;
import software.amazon.awssdk.s3.mockserver.server.helpers.sigv4a.SigV4aVerifier;

public final class AccessPointRegistry {

    public static final AccessPointRegistry EMPTY = new AccessPointRegistry(Collections.<AccessPoint>emptyList());

    public static final String NOT_MODELLED_CODE = "MockServerMockRefused";

    private static final String GLOBAL_ENDPOINT_SUFFIX = ".s3.amazonaws.com";
    private static final String US_EAST_1 = "us-east-1";

    private static final String REQUEST_ID = "<RequestId>MOCKSERVERMOCKREQID0</RequestId>"
            + "<HostId>aGVpbWRhbGwtbW9jay1pZC0yLXBsYWNlaG9sZGVy</HostId>";

    private final List<AccessPoint> accessPoints;
    private final List<MultiRegionAccessPoint> multiRegionAccessPoints;
    private final SigV4aVerifier verifier;

    private AccessPointRegistry(List<AccessPoint> accessPoints) {
        this(accessPoints, Collections.<MultiRegionAccessPoint>emptyList(), null);
    }

    private AccessPointRegistry(List<AccessPoint> accessPoints, List<MultiRegionAccessPoint> multiRegionAccessPoints,
                                SigV4aVerifier verifier) {
        this.accessPoints = accessPoints;
        this.multiRegionAccessPoints = multiRegionAccessPoints;
        this.verifier = verifier;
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

    public AccessPointRegistry withMultiRegionAccessPoints(SigV4aVerifier verifier,
                                                           MultiRegionAccessPoint... multiRegionAccessPoints) {
        Objects.requireNonNull(verifier, "verifier");
        if (this.verifier != null && this.verifier != verifier) {
            throw new IllegalArgumentException("this registry already checks its Multi-Region Access Points with "
                    + "another verifier; add every one with the same verifier");
        }
        List<MultiRegionAccessPoint> list = new ArrayList<>(this.multiRegionAccessPoints);
        for (MultiRegionAccessPoint added : multiRegionAccessPoints) {
            for (MultiRegionAccessPoint held : list) {
                if (held.alias().equals(added.alias())) {
                    throw new IllegalArgumentException("two Multi-Region Access Points share the alias "
                            + added.alias() + ": " + held + ", " + added);
                }
            }
            list.add(added);
        }
        return new AccessPointRegistry(accessPoints, Collections.unmodifiableList(list), verifier);
    }

    public List<MultiRegionAccessPoint> multiRegionAccessPoints() {
        return multiRegionAccessPoints;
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
                + "<Message>not modelled by this mock: " + what.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;") + "</Message>");
    }

    public String bucket(S3Host host, String name) {
        if (host != null && host.style() == S3Host.Style.MULTI_REGION_ACCESS_POINT) {
            for (MultiRegionAccessPoint multiRegionAccessPoint : multiRegionAccessPoints) {
                if (multiRegionAccessPoint.alias().equals(host.bucket())) {
                    return routedBucket(multiRegionAccessPoint, host);
                }
            }
            throw new IllegalArgumentException("no registered Multi-Region Access Point is addressed by host "
                    + host.host());
        }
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
        if (host.style() == S3Host.Style.MULTI_REGION_ACCESS_POINT) {
            return multiRegionRefusal(request, host, head);
        }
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

    private static String signingTime(Request request) {
        List<String> values = request.headers().get("x-amz-date");
        ZonedDateTime signed = ZonedDateTime.parse(values.get(0),
                DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssX"));
        return DateTimeFormatter.RFC_1123_DATE_TIME.format(signed);
    }

    private Response multiRegionRefusal(Request request, S3Host host, boolean head) {
        MultiRegionAccessPoint addressed = null;
        for (MultiRegionAccessPoint candidate : multiRegionAccessPoints) {
            if (candidate.alias().equals(host.bucket())) {
                addressed = candidate;
            }
        }
        if (addressed == null) {
            return notModelled(request, "the Multi-Region Access Point alias " + host.bucket()
                    + ", which no registered one has");
        }
        SigV4aVerifier.Verdict verdict = verifier.verify(request);
        switch (verdict.outcome()) {
            case VERIFIED:
                break;
            case SIGNATURE_MISMATCH:
                return error(403, head, "<Code>SignatureDoesNotMatch</Code><Message>The request signature we"
                        + " calculated does not match the signature you provided. Check your key and signing"
                        + " method.</Message>").toBuilder()
                        .header("Date", signingTime(request))
                        .build();
            default:
                return notModelled(request, "a request to " + addressed.arn() + " whose SigV4A check found "
                        + verdict.outcome() + " (" + verdict.detail() + ")");
        }
        String operation = servedObjectOperation(request);
        if (operation != null && namesTheRoutedBucket(operation) && addressed.buckets().size() != 1) {
            return notModelled(request, operation + " through " + addressed.arn() + ": which of its "
                    + addressed.buckets().size() + " buckets S3 routes it to, and names in its answer, is not"
                    + " captured");
        }
        if (operation == null) {
            return notModelled(request, request.method() + " " + request.path() + " through " + addressed.arn()
                    + ": it lists, or is a subresource, and S3's answer is not captured");
        }
        return null;
    }

    private static String routedBucket(MultiRegionAccessPoint multiRegionAccessPoint, S3Host host) {
        if (multiRegionAccessPoint.buckets().size() != 1) {
            throw new IllegalArgumentException("which of the " + multiRegionAccessPoint.buckets().size()
                    + " buckets of " + multiRegionAccessPoint.arn() + " S3 routes a request to " + host.host()
                    + " is not captured; refusal(Request) refuses such requests");
        }
        return multiRegionAccessPoint.buckets().values().iterator().next();
    }

    private static boolean namesTheRoutedBucket(String operation) {
        return "CreateMultipartUpload".equals(operation) || "CompleteMultipartUpload".equals(operation);
    }

    static String servedObjectOperation(Request request) {
        String path = request.path();
        int q = path.indexOf('?');
        String key = q < 0 ? path : path.substring(0, q);
        if (key.length() <= 1) {
            return null;
        }
        Set<String> query = new HashSet<>();
        if (q >= 0) {
            for (String parameter : path.substring(q + 1).split("&")) {
                int eq = parameter.indexOf('=');
                String name = eq < 0 ? parameter : parameter.substring(0, eq);
                if (!name.isEmpty() && !"x-id".equals(name)) {
                    query.add(name);
                }
            }
        }
        String method = request.method().toUpperCase(Locale.ROOT);
        boolean upload = query.contains("uploadId");
        switch (method) {
            case "PUT":
                if (query.isEmpty()) {
                    return "PutObject";
                }
                return upload && query.contains("partNumber") && query.size() == 2 ? "UploadPart" : null;
            case "GET":
            case "HEAD":
                query.remove("partNumber");
                query.remove("versionId");
                return query.isEmpty() ? ("GET".equals(method) ? "GetObject" : "HeadObject") : null;
            case "DELETE":
                if (query.isEmpty()) {
                    return "DeleteObject";
                }
                return upload && query.size() == 1 ? "AbortMultipartUpload" : null;
            case "POST":
                if (query.size() != 1) {
                    return null;
                }
                if (query.contains("uploads")) {
                    return "CreateMultipartUpload";
                }
                return upload ? "CompleteMultipartUpload" : null;
            default:
                return null;
        }
    }

    private static String redirectHostSuffix(String region) {
        return US_EAST_1.equals(region) ? GLOBAL_ENDPOINT_SUFFIX : ".s3-" + region + ".amazonaws.com";
    }

    public static String accessPointAddressedBy(Request request) {
        S3Host host = S3Host.of(request);
        if (host == null || host.style() == S3Host.Style.UNRECOGNIZED) {
            return null;
        }
        if (host.style() == S3Host.Style.ACCESS_POINT || host.style() == S3Host.Style.MULTI_REGION_ACCESS_POINT) {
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
        AccessPointRegistry that = (AccessPointRegistry) o;
        return accessPoints.equals(that.accessPoints) && multiRegionAccessPoints.equals(that.multiRegionAccessPoints)
                && Objects.equals(verifier, that.verifier);
    }

    @Override
    public int hashCode() {
        return 31 * Objects.hashCode(accessPoints) + multiRegionAccessPoints.hashCode();
    }

    @Override
    public String toString() {
        return "AccessPointRegistry[accessPoints=" + accessPoints + ", multiRegionAccessPoints="
                + multiRegionAccessPoints + "]";
    }
}
