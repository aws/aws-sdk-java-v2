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

package software.amazon.awssdk.s3.mockserver.testarchive;

import java.util.Objects;
import software.amazon.awssdk.s3.mockserver.server.helpers.AccessPoint;
import software.amazon.awssdk.s3.mockserver.server.helpers.MultiRegionAccessPoint;

public final class ResolvedTarget {

    private final S3Target target;
    private final AccessPoint accessPoint;
    private final MultiRegionAccessPoint multiRegionAccessPoint;

    private ResolvedTarget(S3Target target, AccessPoint accessPoint, MultiRegionAccessPoint multiRegionAccessPoint) {
        this.target = Objects.requireNonNull(target, "target");
        this.accessPoint = accessPoint;
        this.multiRegionAccessPoint = multiRegionAccessPoint;
    }

    public static ResolvedTarget of(S3Target target, AccessPoint accessPoint) {
        Objects.requireNonNull(accessPoint, "accessPoint");
        if (target.kind() == S3Target.Kind.MULTI_REGION_ACCESS_POINT) {
            throw new IllegalArgumentException(target + " addresses a Multi-Region Access Point, not " + accessPoint);
        }
        return new ResolvedTarget(target, accessPoint, null);
    }

    public static ResolvedTarget of(S3Target target, MultiRegionAccessPoint multiRegionAccessPoint) {
        Objects.requireNonNull(multiRegionAccessPoint, "multiRegionAccessPoint");
        if (target.kind() != S3Target.Kind.MULTI_REGION_ACCESS_POINT) {
            throw new IllegalArgumentException(target + " does not address a Multi-Region Access Point");
        }
        return new ResolvedTarget(target, null, multiRegionAccessPoint);
    }

    public S3Target target() {
        return target;
    }

    public AccessPoint accessPoint() {
        if (accessPoint == null) {
            throw new IllegalStateException(target + " addresses a Multi-Region Access Point: " + multiRegionAccessPoint);
        }
        return accessPoint;
    }

    public MultiRegionAccessPoint multiRegionAccessPoint() {
        if (multiRegionAccessPoint == null) {
            throw new IllegalStateException(target + " does not address a Multi-Region Access Point: " + accessPoint);
        }
        return multiRegionAccessPoint;
    }

    public String bucket() {
        return accessPoint != null ? target.bucketFor(accessPoint) : target.bucketFor(multiRegionAccessPoint);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        ResolvedTarget that = (ResolvedTarget) o;
        return target == that.target && Objects.equals(accessPoint, that.accessPoint)
                && Objects.equals(multiRegionAccessPoint, that.multiRegionAccessPoint);
    }

    @Override
    public int hashCode() {
        return 31 * (31 * target.hashCode() + Objects.hashCode(accessPoint)) + Objects.hashCode(multiRegionAccessPoint);
    }

    @Override
    public String toString() {
        return "ResolvedTarget[target=" + target + ", "
                + (accessPoint != null ? "accessPoint=" + accessPoint : "multiRegionAccessPoint=" + multiRegionAccessPoint)
                + "]";
    }
}
