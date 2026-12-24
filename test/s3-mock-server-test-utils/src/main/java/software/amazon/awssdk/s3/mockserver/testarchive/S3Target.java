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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import software.amazon.awssdk.s3.mockserver.server.helpers.AccessPoint;
import software.amazon.awssdk.s3.mockserver.server.helpers.MultiRegionAccessPoint;

public enum S3Target {

    AP_ARN("apArn", Kind.S3_ACCESS_POINT, Addressing.ARN),
    AP_ALIAS("apAlias", Kind.S3_ACCESS_POINT, Addressing.ALIAS),
    MRAP_ARN("mrapArn", Kind.MULTI_REGION_ACCESS_POINT, Addressing.ARN),
    FSX_ONTAP_ARN("fsxOntapArn", Kind.FSX_ONTAP, Addressing.ARN),
    FSX_ONTAP_ALIAS("fsxOntapAlias", Kind.FSX_ONTAP, Addressing.ALIAS),
    FSX_OPENZFS_ARN("fsxOpenZfsArn", Kind.FSX_OPENZFS, Addressing.ARN),
    FSX_OPENZFS_ALIAS("fsxOpenZfsAlias", Kind.FSX_OPENZFS, Addressing.ALIAS);

    public enum Kind {
        S3_ACCESS_POINT,
        MULTI_REGION_ACCESS_POINT,
        FSX_ONTAP,
        FSX_OPENZFS
    }

    public enum Addressing {
        ARN,
        ALIAS
    }

    private final String label;
    private final Kind kind;
    private final Addressing addressing;

    S3Target(String label, Kind kind, Addressing addressing) {
        this.label = label;
        this.kind = kind;
        this.addressing = addressing;
    }

    public String label() {
        return label;
    }

    public Kind kind() {
        return kind;
    }

    public Addressing addressing() {
        return addressing;
    }

    public static List<S3Target> accessPointTargets() {
        return ofKind(Kind.S3_ACCESS_POINT);
    }

    public static List<S3Target> ofKind(Kind kind) {
        List<S3Target> targets = new ArrayList<>();
        for (S3Target target : values()) {
            if (target.kind == kind) {
                targets.add(target);
            }
        }
        return Collections.unmodifiableList(targets);
    }

    public String bucketFor(AccessPoint accessPoint) {
        return addressing == Addressing.ARN ? accessPoint.arn() : accessPoint.alias();
    }

    public String bucketFor(MultiRegionAccessPoint multiRegionAccessPoint) {
        return multiRegionAccessPoint.arn();
    }
}
