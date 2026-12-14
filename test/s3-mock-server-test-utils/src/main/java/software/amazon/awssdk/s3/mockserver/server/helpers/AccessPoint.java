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

import java.util.Objects;

public final class AccessPoint {

    private final String name;
    private final String accountId;
    private final String region;
    private final String alias;
    private final String bucket;

    private AccessPoint(String name, String accountId, String region, String alias, String bucket) {
        this.name = Objects.requireNonNull(name, "name");
        this.accountId = Objects.requireNonNull(accountId, "accountId");
        this.region = Objects.requireNonNull(region, "region");
        this.alias = Objects.requireNonNull(alias, "alias");
        this.bucket = Objects.requireNonNull(bucket, "bucket");
        if (!accountId.matches("\\d{12}")) {
            throw new IllegalArgumentException("an AWS account id is 12 digits: " + accountId);
        }
        if (!alias.endsWith(S3Host.ALIAS_SUFFIX)) {
            throw new IllegalArgumentException("an access point alias ends with " + S3Host.ALIAS_SUFFIX + ": " + alias);
        }
    }

    public static AccessPoint of(String name, String accountId, String region, String alias, String bucket) {
        return new AccessPoint(name, accountId, region, alias, bucket);
    }

    public String name() {
        return name;
    }

    public String accountId() {
        return accountId;
    }

    public String region() {
        return region;
    }

    public String alias() {
        return alias;
    }

    public String bucket() {
        return bucket;
    }

    public String arn() {
        return "arn:aws:s3:" + region + ":" + accountId + ":accesspoint/" + name;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        AccessPoint that = (AccessPoint) o;
        return name.equals(that.name) && accountId.equals(that.accountId) && region.equals(that.region)
                && alias.equals(that.alias) && bucket.equals(that.bucket);
    }

    @Override
    public int hashCode() {
        int result = name.hashCode();
        result = 31 * result + accountId.hashCode();
        result = 31 * result + region.hashCode();
        result = 31 * result + alias.hashCode();
        result = 31 * result + bucket.hashCode();
        return result;
    }

    @Override
    public String toString() {
        return "AccessPoint[name=" + name + ", accountId=" + accountId + ", region=" + region + ", alias=" + alias
                + ", bucket=" + bucket + "]";
    }
}
