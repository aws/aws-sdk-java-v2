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

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import software.amazon.awssdk.s3.mockserver.server.Request;

public final class S3Host {

    public enum Style {
        VIRTUAL_HOSTED,
        ACCESS_POINT,
        MULTI_REGION_ACCESS_POINT,
        PATH_STYLE,
        UNRECOGNIZED
    }

    public static final String ALIAS_SUFFIX = "-s3alias";
    public static final String EXTERNAL_ALIAS_SUFFIX = "-ext-s3alias";

    private static final String DNS_SUFFIX = "\\.amazonaws\\.com$";
    private static final Pattern ACCESS_POINT_HOST = Pattern.compile(
            "^([a-z0-9-]+)-(\\d{12})\\.s3-accesspoint(-fips)?(\\.dualstack)?\\.([a-z0-9-]+)" + DNS_SUFFIX);
    private static final Pattern MULTI_REGION_ACCESS_POINT_HOST = Pattern.compile(
            "^([a-z][a-z0-9]*\\.mrap)\\.accesspoint\\.s3-global" + DNS_SUFFIX);
    private static final Pattern VIRTUAL_HOSTED_HOST = Pattern.compile(
            "^([^.]+)\\.s3(-fips)?(\\.dualstack)?(?:[.-]([a-z0-9-]+))?(\\.dualstack)?" + DNS_SUFFIX);
    private static final Pattern PATH_STYLE_HOST = Pattern.compile(
            "^s3(-fips)?(\\.dualstack)?(?:[.-]([a-z0-9-]+))?" + DNS_SUFFIX);
    private static final Pattern REGION = Pattern.compile("^[a-z]{2}(?:-gov)?-[a-z]+-\\d+$");
    private static final String GLOBAL_REGION = "us-east-1";

    private final String host;
    private final Style style;
    private final String bucket;
    private final String accountId;
    private final String region;
    private final boolean fips;
    private final boolean dualstack;

    private S3Host(String host, Style style, String bucket, String accountId, String region, boolean fips,
                   boolean dualstack) {
        this.host = host;
        this.style = style;
        this.bucket = bucket;
        this.accountId = accountId;
        this.region = region;
        this.fips = fips;
        this.dualstack = dualstack;
    }

    public static S3Host parse(String hostHeader) {
        Objects.requireNonNull(hostHeader, "hostHeader");
        int colon = hostHeader.indexOf(':');
        String host = (colon < 0 ? hostHeader : hostHeader.substring(0, colon)).toLowerCase(Locale.ROOT);

        Matcher ap = ACCESS_POINT_HOST.matcher(host);
        if (ap.matches()) {
            return new S3Host(host, Style.ACCESS_POINT, ap.group(1), ap.group(2), ap.group(5),
                    ap.group(3) != null, ap.group(4) != null);
        }
        Matcher mrap = MULTI_REGION_ACCESS_POINT_HOST.matcher(host);
        if (mrap.matches()) {
            return new S3Host(host, Style.MULTI_REGION_ACCESS_POINT, mrap.group(1), null, null, false, false);
        }
        Matcher vh = VIRTUAL_HOSTED_HOST.matcher(host);
        if (vh.matches()) {
            return new S3Host(host, Style.VIRTUAL_HOSTED, vh.group(1), null, regionOf(vh.group(4)),
                    vh.group(2) != null, vh.group(3) != null || vh.group(5) != null);
        }
        Matcher ps = PATH_STYLE_HOST.matcher(host);
        if (ps.matches()) {
            return new S3Host(host, Style.PATH_STYLE, null, null, regionOf(ps.group(3)),
                    ps.group(1) != null, ps.group(2) != null);
        }
        return new S3Host(host, Style.UNRECOGNIZED, null, null, null, false, false);
    }

    public static S3Host of(Request request) {
        List<String> values = request.headers().get("Host");
        return values == null || values.isEmpty() ? null : parse(values.get(0));
    }

    private static String regionOf(String label) {
        if (label == null) {
            return GLOBAL_REGION;
        }
        return REGION.matcher(label).matches() ? label : null;
    }

    public String host() {
        return host;
    }

    public Style style() {
        return style;
    }

    public String bucket() {
        return bucket;
    }

    public String accountId() {
        return accountId;
    }

    public String region() {
        return region;
    }

    public boolean fips() {
        return fips;
    }

    public boolean dualstack() {
        return dualstack;
    }

    public boolean isAlias() {
        return bucket != null && style == Style.VIRTUAL_HOSTED && bucket.endsWith(ALIAS_SUFFIX);
    }

    public boolean isExternalAlias() {
        return isAlias() && bucket.endsWith(EXTERNAL_ALIAS_SUFFIX);
    }

    public boolean pathIsKey() {
        return style == Style.VIRTUAL_HOSTED || style == Style.ACCESS_POINT
                || style == Style.MULTI_REGION_ACCESS_POINT;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        S3Host that = (S3Host) o;
        return fips == that.fips && dualstack == that.dualstack && host.equals(that.host) && style == that.style
                && Objects.equals(bucket, that.bucket) && Objects.equals(accountId, that.accountId)
                && Objects.equals(region, that.region);
    }

    @Override
    public int hashCode() {
        int result = host.hashCode();
        result = 31 * result + style.hashCode();
        result = 31 * result + Objects.hashCode(bucket);
        result = 31 * result + Objects.hashCode(accountId);
        result = 31 * result + Objects.hashCode(region);
        result = 31 * result + Boolean.hashCode(fips);
        result = 31 * result + Boolean.hashCode(dualstack);
        return result;
    }

    @Override
    public String toString() {
        return "S3Host[host=" + host + ", style=" + style + ", bucket=" + bucket + ", accountId=" + accountId
                + ", region=" + region + ", fips=" + fips + ", dualstack=" + dualstack + "]";
    }
}
