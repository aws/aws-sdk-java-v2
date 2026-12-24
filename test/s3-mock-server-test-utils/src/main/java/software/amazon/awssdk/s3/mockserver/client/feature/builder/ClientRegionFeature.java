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

package software.amazon.awssdk.s3.mockserver.client.feature.builder;

import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.s3.mockserver.client.feature.AbstractFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.Category;

public final class ClientRegionFeature extends AbstractFeature<Region> {

    public ClientRegionFeature() {
        super("clientRegion", Region.class);
        onSync((b, v) -> b.region(v));
        onAsync((b, v) -> b.region(v));
        onCrt((b, v) -> b.region(v));
    }

    @Override
    public Category<Region> defaultCategory(Class<?> paramType) {
        return new Unset();
    }

    public static final class Unset implements Category<Region> {
        @Override
        public Region value() {
            return null;
        }
    }

    public static final class EuWest1 implements Category<Region> {
        @Override
        public Region value() {
            return Region.EU_WEST_1;
        }
    }

    public static final class UsEast1 implements Category<Region> {
        @Override
        public Region value() {
            return Region.US_EAST_1;
        }
    }
}
