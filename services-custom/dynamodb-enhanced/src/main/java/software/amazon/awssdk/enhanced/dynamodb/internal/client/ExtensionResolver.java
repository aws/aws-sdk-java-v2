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

package software.amazon.awssdk.enhanced.dynamodb.internal.client;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClientExtension;
import software.amazon.awssdk.enhanced.dynamodb.extensions.AtomicCounterExtension;
import software.amazon.awssdk.enhanced.dynamodb.extensions.TimeToLiveExtension;
import software.amazon.awssdk.enhanced.dynamodb.extensions.VersionedRecordExtension;
import software.amazon.awssdk.enhanced.dynamodb.internal.extensions.ChainExtension;

/**
 * Static module to assist with the initialization of an extension for a DynamoDB Enhanced Client based on supplied
 * configuration.
 */
@SdkInternalApi
public final class ExtensionResolver {
    private static final DynamoDbEnhancedClientExtension DEFAULT_VERSIONED_RECORD_EXTENSION =
        VersionedRecordExtension.builder().build();
    private static final DynamoDbEnhancedClientExtension DEFAULT_ATOMIC_COUNTER_EXTENSION =
        AtomicCounterExtension.builder().build();
    private static final List<DynamoDbEnhancedClientExtension> DEFAULT_EXTENSIONS =
        Arrays.asList(DEFAULT_VERSIONED_RECORD_EXTENSION, DEFAULT_ATOMIC_COUNTER_EXTENSION);

    private ExtensionResolver() {
    }

    /**
     * Static provider for the default extensions that are bundled with the DynamoDB Enhanced Client. Currently this is
     * the {@link software.amazon.awssdk.enhanced.dynamodb.extensions.VersionedRecordExtension} and the
     * {@link software.amazon.awssdk.enhanced.dynamodb.extensions.AtomicCounterExtension}.
     *
     * <p>{@link software.amazon.awssdk.enhanced.dynamodb.extensions.TimeToLiveExtension} is opt-in and must be
     * registered explicitly when creating the enhanced client.
     *
     * These extensions will be used by default unless overridden in the enhanced client builder.
     */
    public static List<DynamoDbEnhancedClientExtension> defaultExtensions() {
        return DEFAULT_EXTENSIONS;
    }

    /**
     * Resolves a list of extensions into a single extension. If the list is a singleton, will just return that extension
     * otherwise it will combine them with the {@link software.amazon.awssdk.enhanced.dynamodb.internal.extensions.ChainExtension}
     * meta-extension using the order provided in the list.
     *
     * <p>{@link TimeToLiveExtension} is kept at most once among <em>top-level</em> list entries (first occurrence).
     * Duplicate top-level registration is unnecessary and would otherwise emit overlapping {@code if_not_exists}
     * update actions for {@code TtlWriteMode.UPDATE_IF_NOT_EXISTS}. Nested {@link ChainExtension} wrappers are not
     * unwrapped here; more than one {@code TimeToLiveExtension} after flattening nested chains fails later when a
     * mapped table is created or {@code updateTimeToLive} is called.
     *
     * @param extensions A list of extensions to be combined in strict order
     * @return A single extension that combines all the supplied extensions or null if no extensions were provided
     */
    public static DynamoDbEnhancedClientExtension resolveExtensions(List<DynamoDbEnhancedClientExtension> extensions) {
        if (extensions == null || extensions.isEmpty()) {
            return null;
        }

        List<DynamoDbEnhancedClientExtension> resolved = dedupeTimeToLiveExtensions(extensions);

        if (resolved.size() == 1) {
            return resolved.get(0);
        }

        return ChainExtension.create(resolved);
    }

    private static List<DynamoDbEnhancedClientExtension> dedupeTimeToLiveExtensions(
        List<DynamoDbEnhancedClientExtension> extensions) {
        boolean seenTimeToLiveExtension = false;
        List<DynamoDbEnhancedClientExtension> resolved = new ArrayList<>(extensions.size());
        for (DynamoDbEnhancedClientExtension extension : extensions) {
            if (extension instanceof TimeToLiveExtension) {
                if (seenTimeToLiveExtension) {
                    continue;
                }
                seenTimeToLiveExtension = true;
            }
            resolved.add(extension);
        }
        return resolved;
    }
}
