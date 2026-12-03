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

package software.amazon.awssdk.s3.mockserver.testarchive.helpers;

import software.amazon.awssdk.regions.Region;

public final class MockBucket {

    public static final String ACCOUNT_ID = "000000000000";

    public static final Region REGION = Region.US_WEST_2;

    public static final String NAME = "mockserver-sdk-testing-" + ACCOUNT_ID + "-" + REGION.id() + "-an";

    public static final String VERSIONED_NAME = "mockserver-sdk-versioned-" + ACCOUNT_ID + "-" + REGION.id() + "-an";

    private MockBucket() {
    }
}
