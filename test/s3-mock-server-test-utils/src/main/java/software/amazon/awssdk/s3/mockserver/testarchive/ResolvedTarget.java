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

public final class ResolvedTarget {

    private final S3Target target;
    private final AccessPoint accessPoint;

    private ResolvedTarget(S3Target target, AccessPoint accessPoint) {
        this.target = Objects.requireNonNull(target, "target");
        this.accessPoint = Objects.requireNonNull(accessPoint, "accessPoint");
    }

    public static ResolvedTarget of(S3Target target, AccessPoint accessPoint) {
        return new ResolvedTarget(target, accessPoint);
    }

    public S3Target target() {
        return target;
    }

    public AccessPoint accessPoint() {
        return accessPoint;
    }

    public String bucket() {
        return target.bucketFor(accessPoint);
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
        return target == that.target && accessPoint.equals(that.accessPoint);
    }

    @Override
    public int hashCode() {
        return 31 * target.hashCode() + accessPoint.hashCode();
    }

    @Override
    public String toString() {
        return "ResolvedTarget[target=" + target + ", accessPoint=" + accessPoint + "]";
    }
}
