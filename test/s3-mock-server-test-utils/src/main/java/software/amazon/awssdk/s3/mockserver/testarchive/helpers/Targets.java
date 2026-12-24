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

import java.util.ArrayList;
import java.util.List;
import software.amazon.awssdk.s3.mockserver.testarchive.Dimension;
import software.amazon.awssdk.s3.mockserver.testarchive.S3Target;

public final class Targets {

    private Targets() {
    }

    public static Dimension<S3Target> of(S3Target... targets) {
        if (targets == null) {
            throw new IllegalArgumentException("the targets are null; list at least one");
        }
        List<S3Target> values = new ArrayList<>();
        for (S3Target target : targets) {
            if (target == null) {
                throw new IllegalArgumentException("a target is null");
            }
            if (values.contains(target)) {
                throw new IllegalArgumentException("target " + target + " is listed twice");
            }
            values.add(target);
        }
        return Dimension.of("target", S3Target::label, values);
    }
}
