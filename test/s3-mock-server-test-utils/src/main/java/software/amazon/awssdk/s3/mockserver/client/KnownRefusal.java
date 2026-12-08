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

package software.amazon.awssdk.s3.mockserver.client;

import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import software.amazon.awssdk.s3.mockserver.client.feature.BooleanFeature.State;
import software.amazon.awssdk.s3.mockserver.client.feature.Category;
import software.amazon.awssdk.s3.mockserver.client.feature.Feature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.AccelerateFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.PathStyleFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.deprecated.DeprecatedAccelerateFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.deprecated.DeprecatedChecksumValidationFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.deprecated.DeprecatedPathStyleFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.serviceconfig.ChunkedEncodingFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;

public enum KnownRefusal {

    ACCELERATE_WITH_PATH_STYLE("Accelerate mode cannot be used with path style addressing",
            KnownRefusal::acceleratesWithPathStyle),

    DEPRECATED_CHECKSUM_VALIDATION("Checksum behavior has been configured on both S3Configuration and the"
            + " client/global level",
            KnownRefusal::setsDeprecatedChecksumValidation),

    CRT_ASYNC_WITHOUT_CHUNKED_ENCODING("chunkedEncoding=false is not built on the CRT HTTP client",
            KnownRefusal::crtAsyncWithoutChunkedEncoding);

    private final String message;
    private final Predicate<ClientConfig> appliesTo;

    KnownRefusal(String message, Predicate<ClientConfig> appliesTo) {
        this.message = message;
        this.appliesTo = appliesTo;
    }

    public String message() {
        return message;
    }

    public boolean appliesTo(ClientConfig config) {
        return appliesTo.test(config);
    }

    public static Optional<KnownRefusal> explaining(ClientConfig config, Throwable failure) {
        for (KnownRefusal refusal : values()) {
            if (refusal.appliesTo(config) && carries(failure, refusal.message)) {
                return Optional.of(refusal);
            }
        }
        return Optional.empty();
    }

    private static boolean carries(Throwable failure, String text) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t.getMessage() != null && t.getMessage().contains(text)) {
                return true;
            }
        }
        return false;
    }

    private static boolean acceleratesWithPathStyle(ClientConfig config) {
        return isTrue(config, AccelerateFeature.class, DeprecatedAccelerateFeature.class)
                && isTrue(config, PathStyleFeature.class, DeprecatedPathStyleFeature.class);
    }

    private static boolean setsDeprecatedChecksumValidation(ClientConfig config) {
        Object value = selected(config, DeprecatedChecksumValidationFeature.class);
        return value == State.TRUE || value == State.FALSE;
    }

    private static boolean crtAsyncWithoutChunkedEncoding(ClientConfig config) {
        return selected(config, HttpClientFeature.class) == HttpClient.Type.AWS_CRT_ASYNC
                && selected(config, ChunkedEncodingFeature.class) == State.FALSE;
    }

    private static boolean isTrue(ClientConfig config, Class<? extends Feature<?>> knob,
                                  Class<? extends Feature<?>> deprecatedTwin) {
        return selected(config, knob) == State.TRUE || selected(config, deprecatedTwin) == State.TRUE;
    }

    private static Object selected(ClientConfig config, Class<? extends Feature<?>> type) {
        for (Map.Entry<Feature<?>, Category<?>> entry : config.entries().entrySet()) {
            if (type.isInstance(entry.getKey())) {
                return entry.getValue().value();
            }
        }
        return null;
    }
}
