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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

public final class MultiRegionAccessPoint {

    public static final String ALIAS_SUFFIX = ".mrap";
    public static final String HOST_SUFFIX = ".accesspoint.s3-global.amazonaws.com";

    private static final Pattern ALIAS = Pattern.compile("[a-z][a-z0-9]*\\.mrap");

    private final String name;
    private final String accountId;
    private final String alias;
    private final Map<String, String> buckets;

    private MultiRegionAccessPoint(String name, String accountId, String alias, Map<String, String> buckets) {
        this.name = Objects.requireNonNull(name, "name");
        this.accountId = Objects.requireNonNull(accountId, "accountId");
        this.alias = Objects.requireNonNull(alias, "alias");
        if (!accountId.matches("\\d{12}")) {
            throw new IllegalArgumentException("an AWS account id is 12 digits: " + accountId);
        }
        if (!ALIAS.matcher(alias).matches()) {
            throw new IllegalArgumentException("a Multi-Region Access Point alias is <a letter, then letters or digits>"
                    + ALIAS_SUFFIX + ": " + alias);
        }
        if (buckets.isEmpty()) {
            throw new IllegalArgumentException("a Multi-Region Access Point routes to at least one bucket");
        }
        this.buckets = Collections.unmodifiableMap(new LinkedHashMap<>(buckets));
    }

    public static MultiRegionAccessPoint of(String name, String accountId, String alias, Map<String, String> buckets) {
        return new MultiRegionAccessPoint(name, accountId, alias, Objects.requireNonNull(buckets, "buckets"));
    }

    public String name() {
        return name;
    }

    public String accountId() {
        return accountId;
    }

    public String alias() {
        return alias;
    }

    public Map<String, String> buckets() {
        return buckets;
    }

    public List<String> regions() {
        return Collections.unmodifiableList(new ArrayList<>(buckets.keySet()));
    }

    public String arn() {
        return "arn:aws:s3::" + accountId + ":accesspoint/" + alias;
    }

    public String host() {
        return alias + HOST_SUFFIX;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        MultiRegionAccessPoint that = (MultiRegionAccessPoint) o;
        return name.equals(that.name) && accountId.equals(that.accountId) && alias.equals(that.alias)
                && buckets.equals(that.buckets);
    }

    @Override
    public int hashCode() {
        int result = name.hashCode();
        result = 31 * result + accountId.hashCode();
        result = 31 * result + alias.hashCode();
        result = 31 * result + buckets.hashCode();
        return result;
    }

    @Override
    public String toString() {
        return "MultiRegionAccessPoint[name=" + name + ", accountId=" + accountId + ", alias=" + alias
                + ", buckets=" + buckets + "]";
    }
}
