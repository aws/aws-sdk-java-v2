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

package software.amazon.awssdk.s3.mockserver.server.helpers.fsx;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Request;
import software.amazon.awssdk.services.s3.model.UploadPartCopyRequest;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.utils.ImmutableMap;

public final class FsxForbiddenHeaderList {

    public enum Operation {
        PUT_OBJECT, CREATE_MULTIPART_UPLOAD, UPLOAD_PART, UPLOAD_PART_COPY, COMPLETE_MULTIPART_UPLOAD, COPY_OBJECT,
        GET_OBJECT, HEAD_OBJECT, OTHER;

        public static Operation of(S3Request request) {
            if (request instanceof PutObjectRequest) {
                return PUT_OBJECT;
            }
            if (request instanceof CreateMultipartUploadRequest) {
                return CREATE_MULTIPART_UPLOAD;
            }
            if (request instanceof UploadPartRequest) {
                return UPLOAD_PART;
            }
            if (request instanceof UploadPartCopyRequest) {
                return UPLOAD_PART_COPY;
            }
            if (request instanceof CompleteMultipartUploadRequest) {
                return COMPLETE_MULTIPART_UPLOAD;
            }
            if (request instanceof CopyObjectRequest) {
                return COPY_OBJECT;
            }
            if (request instanceof GetObjectRequest) {
                return GET_OBJECT;
            }
            if (request instanceof HeadObjectRequest) {
                return HEAD_OBJECT;
            }
            return OTHER;
        }

        public static Operation of(CapturedRequest request) {
            Map<String, List<String>> q = request.queryParameters();
            boolean uploadId = q.containsKey("uploadId");
            boolean copy = request.headers().containsKey("x-amz-copy-source");
            switch (request.method()) {
                case "PUT":
                    if (uploadId) {
                        return copy ? UPLOAD_PART_COPY : UPLOAD_PART;
                    }
                    if (q.containsKey("acl") || q.containsKey("tagging") || q.containsKey("retention")
                            || q.containsKey("legal-hold")) {
                        return OTHER;
                    }
                    return copy ? COPY_OBJECT : PUT_OBJECT;
                case "POST":
                    return q.containsKey("uploads") ? CREATE_MULTIPART_UPLOAD
                            : uploadId ? COMPLETE_MULTIPART_UPLOAD : OTHER;
                case "GET":
                    return q.containsKey("uploadId") || q.containsKey("list-type") || q.containsKey("tagging")
                            || q.containsKey("acl") || q.containsKey("attributes") ? OTHER : GET_OBJECT;
                case "HEAD":
                    return HEAD_OBJECT;
                default:
                    return OTHER;
            }
        }
    }

    public static final Set<String> FORBIDDEN_ON_EVERY_OPERATION = headers(Groups.EVERY_OPERATION);

    public static final Map<Operation, Set<String>> FORBIDDEN_HEADERS =
            ImmutableMap.<Operation, Set<String>>builder()
                    .put(Operation.PUT_OBJECT, headers(Groups.EVERY_OPERATION, Groups.READ_CONDITIONALS,
                            Groups.WRITE_CONDITIONALS, Groups.RANGE_AND_RENAME))
                    .put(Operation.CREATE_MULTIPART_UPLOAD, headers(Groups.EVERY_OPERATION, Groups.ETAG_CONDITIONALS))
                    .put(Operation.UPLOAD_PART, headers(Groups.EVERY_OPERATION, Groups.READ_CONDITIONALS,
                            Groups.WRITE_CONDITIONALS, Groups.RANGE_AND_RENAME, Groups.PART_ATTRIBUTES,
                            Groups.OBJECT_ATTRIBUTES))
                    .put(Operation.UPLOAD_PART_COPY, headers(Groups.EVERY_OPERATION, Groups.READ_CONDITIONALS,
                            Groups.WRITE_CONDITIONALS, Groups.RANGE_AND_RENAME, Groups.PART_ATTRIBUTES))
                    .put(Operation.COMPLETE_MULTIPART_UPLOAD, headers(Groups.EVERY_OPERATION, Groups.READ_CONDITIONALS,
                            Groups.WRITE_CONDITIONALS, Groups.ACL))
                    .put(Operation.COPY_OBJECT, headers(Groups.EVERY_OPERATION, Groups.READ_CONDITIONALS,
                            Groups.WRITE_CONDITIONALS, Groups.RANGE))
                    .put(Operation.GET_OBJECT, headers(Groups.EVERY_OPERATION, Groups.ACL))
                    .put(Operation.HEAD_OBJECT, headers(Groups.EVERY_OPERATION, Groups.ACL))
                    .build();

    public static final Map<Operation, Set<String>> ONTAP_FORBIDDEN_HEADERS = ImmutableMap.of(
            Operation.COPY_OBJECT, headers(Groups.COPY_SOURCE_CONDITIONALS),
            Operation.GET_OBJECT, headers(Groups.IF_RANGE));

    public static final Map<Operation, Set<String>> OPENZFS_US_WEST_2_FORBIDDEN_HEADERS = ImmutableMap.of(
            Operation.COMPLETE_MULTIPART_UPLOAD, headers(Groups.MP_OBJECT_SIZE));

    private static final class Groups {
        static final String[] EVERY_OPERATION = {
            "x-amz-bypass-governance-retention",
            "x-amz-copy-source-server-side-encryption-customer-algorithm",
            "x-amz-copy-source-server-side-encryption-customer-key",
            "x-amz-copy-source-server-side-encryption-customer-key-md5",
            "x-amz-grant-full-control",
            "x-amz-grant-read",
            "x-amz-grant-read-acp",
            "x-amz-grant-write-acp",
            "x-amz-mfa",
            "x-amz-object-lock-event-hold",
            "x-amz-object-lock-event-hold-duration-days",
            "x-amz-object-lock-event-hold-duration-years",
            "x-amz-object-lock-legal-hold",
            "x-amz-object-lock-mode",
            "x-amz-object-lock-retain-until-date",
            "x-amz-server-side-encryption-bucket-key-enabled",
            "x-amz-server-side-encryption-context",
            "x-amz-server-side-encryption-customer-algorithm",
            "x-amz-server-side-encryption-customer-key",
            "x-amz-server-side-encryption-customer-key-md5",
            "x-amz-transfer-encoding",
            "x-amz-website-redirect-location",
            "x-amz-write-offset-bytes"
        };
        static final String[] READ_CONDITIONALS = {"if-match", "if-none-match", "if-modified-since", "if-unmodified-since"};
        static final String[] ETAG_CONDITIONALS = {"if-match", "if-none-match"};
        static final String[] WRITE_CONDITIONALS = {
            "x-amz-if-match-initiated-time", "x-amz-if-match-last-modified-time", "x-amz-if-match-size"
        };
        static final String[] RANGE_AND_RENAME = {"content-range", "x-amz-rename-source"};
        static final String[] PART_ATTRIBUTES = {"x-amz-acl", "x-amz-meta-*"};
        static final String[] OBJECT_ATTRIBUTES = {"x-amz-storage-class", "x-amz-tagging"};
        static final String[] ACL = {"x-amz-acl"};
        static final String[] RANGE = {"range"};
        static final String[] COPY_SOURCE_CONDITIONALS = {
            "x-amz-copy-source-if-match", "x-amz-copy-source-if-modified-since", "x-amz-copy-source-if-none-match",
            "x-amz-copy-source-if-unmodified-since"
        };
        static final String[] IF_RANGE = {"if-range"};
        static final String[] MP_OBJECT_SIZE = {"x-amz-mp-object-size"};

        private Groups() {
        }
    }

    private FsxForbiddenHeaderList() {
    }

    public static Set<String> forbidden(FsxProfile kind, FsxProfile.Deployment deployment, Operation operation) {
        Set<String> out = new TreeSet<>(FORBIDDEN_HEADERS.getOrDefault(operation, FORBIDDEN_ON_EVERY_OPERATION));
        if (kind == FsxProfile.ONTAP) {
            out.addAll(ONTAP_FORBIDDEN_HEADERS.getOrDefault(operation, Collections.<String>emptySet()));
        }
        if (kind == FsxProfile.OPENZFS && deployment == FsxProfile.Deployment.US_WEST_2) {
            out.addAll(OPENZFS_US_WEST_2_FORBIDDEN_HEADERS.getOrDefault(operation, Collections.<String>emptySet()));
        }
        return Collections.unmodifiableSet(out);
    }

    public static List<String> violations(List<CapturedRequest> requests, FsxProfile kind,
                                          FsxProfile.Deployment deployment, Collection<String> requestedByTheRow) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(deployment, "deployment");
        Set<String> requested = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        requested.addAll(requestedByTheRow);
        List<String> out = new ArrayList<>();
        for (CapturedRequest request : requests) {
            Operation op = Operation.of(request);
            Set<String> forbidden = forbidden(kind, deployment, op);
            for (Map.Entry<String, List<String>> h : request.headers().entrySet()) {
                String name = h.getKey().toLowerCase(Locale.ROOT);
                if (requested.contains(name)) {
                    continue;
                }
                String value = h.getValue() == null || h.getValue().isEmpty() ? "" : h.getValue().get(0);
                boolean listed = forbidden.contains(name)
                        || name.startsWith("x-amz-meta-") && forbidden.contains("x-amz-meta-*");
                boolean stripped = "x-amz-transfer-encoding".equals(name) && "chunked".equals(value);
                if (listed && !stripped) {
                    out.add(op + " " + name);
                }
            }
        }
        return out;
    }

    private static Set<String> headers(String[]... groups) {
        Set<String> out = new TreeSet<>();
        for (String[] group : groups) {
            out.addAll(Arrays.asList(group));
        }
        return Collections.unmodifiableSet(out);
    }
}
