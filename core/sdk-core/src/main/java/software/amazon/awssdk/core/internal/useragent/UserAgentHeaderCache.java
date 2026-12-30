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

package software.amazon.awssdk.core.internal.useragent;

import static software.amazon.awssdk.core.internal.useragent.UserAgentConstant.SPACE;
import static software.amazon.awssdk.utils.StringUtils.trim;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReferenceArray;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.core.ApiName;
import software.amazon.awssdk.core.client.config.SdkAdvancedClientOption;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.useragent.AdditionalMetadata;
import software.amazon.awssdk.utils.Logger;
import software.amazon.awssdk.utils.StringUtils;

/**
 * The parts of the {@code User-Agent} header that depend only on a client configuration, derived once per
 * configuration instance, and the last few header values built from them.
 *
 * <p>The cache retains the {@link Snapshot} of one configuration instance, identified by reference. A snapshot that has
 * been requested twice is never displaced; one requested only once is replaced by the snapshot of the next configuration
 * requested. This keeps a configuration that recurs on every call ahead of configurations that are built for one call.
 *
 * <p>Each {@link Snapshot} keeps up to {@value #MAX_HEADER_VALUES} header values, each with the business metric
 * list, the metadata list and the custom api name list it was built from. Keeping more than one lets a client that
 * mixes operations with different metadata, metrics or api names reuse each value: an S3 client that uploads from
 * strings and files, downloads to bytes and streams, and lists with a paginator produces 6 distinct values.
 */
@SdkInternalApi
@ThreadSafe
public final class UserAgentHeaderCache {
    static final int MAX_HEADER_VALUES = 8;

    private static final String HEADER_USER_AGENT = "User-Agent";

    private static final Logger log = Logger.loggerFor(UserAgentHeaderCache.class);

    private volatile Snapshot snapshot;

    /**
     * Returns the user agent values of this configuration instance: the retained snapshot if it was derived from this
     * instance, otherwise a new one, which is retained unless the retained snapshot has been reused.
     */
    public Snapshot forConfiguration(SdkClientConfiguration configuration) {
        Snapshot retained = snapshot;
        if (retained != null && retained.configuration == configuration) {
            if (!retained.reused) {
                retained.reused = true;
            }
            return retained;
        }
        Snapshot fresh = new Snapshot(configuration);
        if (retained == null || !retained.reused) {
            snapshot = fresh;
        }
        return fresh;
    }

    /**
     * The user agent values of one client configuration, and the last header values built from them.
     */
    @ThreadSafe
    public static final class Snapshot {
        private final SdkClientConfiguration configuration;
        private final String prefix;
        private final String suffix;
        private final boolean userAgentInAdditionalHeaders;

        /**
         * Written round-robin on a miss. Racing threads build equal values from equal lists, so a lost write costs one
         * rebuild.
         */
        private final AtomicReferenceArray<HeaderValue> headerValues = new AtomicReferenceArray<>(MAX_HEADER_VALUES);

        /**
         * The slot the next miss writes. Updated without synchronization: a lost update only means two misses write the
         * same slot.
         */
        private int nextSlot;

        /**
         * Whether a later call used the configuration this snapshot was derived from. Written once, from false to true.
         */
        private volatile boolean reused;

        private Snapshot(SdkClientConfiguration clientConfiguration) {
            this.configuration = clientConfiguration;
            this.prefix = buildPrefix(clientConfiguration);
            String userSuffix = trim(clientConfiguration.option(SdkAdvancedClientOption.USER_AGENT_SUFFIX));
            this.suffix = StringUtils.isEmpty(userSuffix) ? null : userSuffix;
            Map<String, List<String>> additionalHeaders =
                clientConfiguration.option(SdkClientOption.ADDITIONAL_HTTP_HEADERS);
            this.userAgentInAdditionalHeaders = additionalHeaders != null && additionalHeaders.containsKey(HEADER_USER_AGENT);
        }

        private static String buildPrefix(SdkClientConfiguration clientConfiguration) {
            String clientUserAgent = clientConfiguration.option(SdkClientOption.CLIENT_USER_AGENT);
            if (clientUserAgent == null) {
                log.warn(() -> "Client user agent configuration is missing, so request user agent will be incomplete.");
                clientUserAgent = "";
            }

            String userPrefix = trim(clientConfiguration.option(SdkAdvancedClientOption.USER_AGENT_PREFIX));
            if (StringUtils.isEmpty(userPrefix)) {
                return clientUserAgent;
            }
            return userPrefix + SPACE + clientUserAgent;
        }

        /**
         * Returns the optional user prefix followed by the client user agent, which every header value starts with.
         */
        public String prefix() {
            return prefix;
        }

        /**
         * Returns the trimmed user agent suffix, or null if none is configured.
         */
        public String suffix() {
            return suffix;
        }

        /**
         * Returns whether the client's additional HTTP headers already carry a {@code User-Agent}.
         */
        public boolean userAgentInAdditionalHeaders() {
            return userAgentInAdditionalHeaders;
        }

        /**
         * Returns a retained header value built from business metrics, metadata and custom api names equal to these, or
         * null.
         */
        public String headerValue(List<String> businessMetrics,
                                  List<AdditionalMetadata> metadata,
                                  List<ApiName> apiNames) {
            for (int i = 0; i < MAX_HEADER_VALUES; i++) {
                HeaderValue retained = headerValues.get(i);
                if (retained != null
                    && businessMetrics.equals(retained.businessMetrics)
                    && Objects.equals(metadata, retained.metadata)
                    && apiNames.equals(retained.apiNames)) {
                    return retained.value;
                }
            }
            return null;
        }

        /**
         * Retains a header value built from these business metrics, this metadata and these custom api names. The lists
         * are copied because they belong to the call.
         */
        public void retainHeaderValue(List<String> businessMetrics,
                                      List<AdditionalMetadata> metadata,
                                      List<ApiName> apiNames,
                                      String value) {
            int slot = nextSlot;
            nextSlot = (slot + 1) % MAX_HEADER_VALUES;
            headerValues.set(slot, new HeaderValue(new ArrayList<>(businessMetrics),
                                                   metadata == null ? null : new ArrayList<>(metadata),
                                                   new ArrayList<>(apiNames),
                                                   value));
        }
    }

    private static final class HeaderValue {
        private final List<String> businessMetrics;
        private final List<AdditionalMetadata> metadata;
        private final List<ApiName> apiNames;
        private final String value;

        private HeaderValue(List<String> businessMetrics,
                            List<AdditionalMetadata> metadata,
                            List<ApiName> apiNames,
                            String value) {
            this.businessMetrics = businessMetrics;
            this.metadata = metadata;
            this.apiNames = apiNames;
            this.value = value;
        }
    }
}
