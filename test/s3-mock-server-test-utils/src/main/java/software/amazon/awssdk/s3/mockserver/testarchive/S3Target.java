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

import software.amazon.awssdk.s3.mockserver.server.helpers.AccessPoint;

public enum S3Target {

    AP_ARN("apArn", Kind.S3_ACCESS_POINT, Addressing.ARN),
    AP_ALIAS("apAlias", Kind.S3_ACCESS_POINT, Addressing.ALIAS);

    public enum Kind {
        S3_ACCESS_POINT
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

    public String bucketFor(AccessPoint accessPoint) {
        return addressing == Addressing.ARN ? accessPoint.arn() : accessPoint.alias();
    }
}
