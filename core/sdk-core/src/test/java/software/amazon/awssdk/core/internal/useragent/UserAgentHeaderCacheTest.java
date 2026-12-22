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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.ApiName;
import software.amazon.awssdk.core.client.config.SdkAdvancedClientOption;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.internal.http.HttpClientDependencies;
import software.amazon.awssdk.core.useragent.AdditionalMetadata;

class UserAgentHeaderCacheTest {
    private static final String CLIENT_USER_AGENT = "aws-sdk-java/2.0 ua/2.1";
    private static final List<ApiName> NO_API_NAMES = Collections.emptyList();

    @Test
    void forConfiguration_withSameConfigurationAgain_returnsSameSnapshot() {
        SdkClientConfiguration config = config(null, null);
        UserAgentHeaderCache cache = new UserAgentHeaderCache();

        assertThat(cache.forConfiguration(config)).isSameAs(cache.forConfiguration(config));
    }

    @Test
    void forConfiguration_whenRetainedSnapshotWasReused_otherConfigurationDoesNotDisplaceIt() {
        SdkClientConfiguration clientConfig = config(null, "client-suffix");
        UserAgentHeaderCache cache = new UserAgentHeaderCache();
        UserAgentHeaderCache.Snapshot clientSnapshot = cache.forConfiguration(clientConfig);
        cache.forConfiguration(clientConfig);

        UserAgentHeaderCache.Snapshot pluginSnapshot = cache.forConfiguration(config(null, "plugin-suffix"));

        assertThat(pluginSnapshot.suffix()).isEqualTo("plugin-suffix");
        assertThat(cache.forConfiguration(clientConfig)).isSameAs(clientSnapshot);
    }

    @Test
    void forConfiguration_whenRetainedSnapshotWasNotReused_nextConfigurationDisplacesIt() {
        SdkClientConfiguration clientConfig = config(null, "client-suffix");
        UserAgentHeaderCache cache = new UserAgentHeaderCache();
        cache.forConfiguration(config(null, "plugin-suffix"));

        UserAgentHeaderCache.Snapshot clientSnapshot = cache.forConfiguration(clientConfig);

        assertThat(clientSnapshot.suffix()).isEqualTo("client-suffix");
        assertThat(cache.forConfiguration(clientConfig)).isSameAs(clientSnapshot);
    }

    @Test
    void forConfiguration_withPrefixAndSuffix_trimsThemAndPutsPrefixFirst() {
        SdkClientConfiguration config = config("  my-prefix  ", " my-suffix ");

        UserAgentHeaderCache.Snapshot snapshot = new UserAgentHeaderCache().forConfiguration(config);

        assertThat(snapshot.prefix()).isEqualTo("my-prefix " + CLIENT_USER_AGENT);
        assertThat(snapshot.suffix()).isEqualTo("my-suffix");
        assertThat(snapshot.userAgentInAdditionalHeaders()).isFalse();
    }

    @Test
    void forConfiguration_withBlankPrefixAndSuffix_ignoresThem() {
        SdkClientConfiguration config = config("   ", "   ");

        UserAgentHeaderCache.Snapshot snapshot = new UserAgentHeaderCache().forConfiguration(config);

        assertThat(snapshot.prefix()).isEqualTo(CLIENT_USER_AGENT);
        assertThat(snapshot.suffix()).isNull();
    }

    @Test
    void forConfiguration_withUserAgentInAdditionalHeaders_reportsIt() {
        SdkClientConfiguration config =
            config(null, null).toBuilder()
                              .option(SdkClientOption.ADDITIONAL_HTTP_HEADERS,
                                      Collections.singletonMap("User-Agent", Collections.singletonList("custom/1.0")))
                              .build();

        UserAgentHeaderCache.Snapshot snapshot = new UserAgentHeaderCache().forConfiguration(config);

        assertThat(snapshot.userAgentInAdditionalHeaders()).isTrue();
    }

    @Test
    void httpClientDependencies_toBuilder_sharesCacheAcrossCopies() {
        SdkClientConfiguration config = config(null, null);
        HttpClientDependencies dependencies = HttpClientDependencies.builder().clientConfiguration(config).build();

        HttpClientDependencies copy = dependencies.toBuilder().clientConfiguration(config).build();

        assertThat(copy.userAgentHeaderCache()).isSameAs(dependencies.userAgentHeaderCache());
        assertThat(copy.userAgentHeaderCache().forConfiguration(copy.clientConfiguration()))
            .isSameAs(dependencies.userAgentHeaderCache().forConfiguration(config));
    }

    @Test
    void headerValue_whenNothingRetained_returnsNull() {
        UserAgentHeaderCache.Snapshot snapshot = snapshot();

        assertThat(snapshot.headerValue(Arrays.asList("E", "N"), null, NO_API_NAMES)).isNull();
    }

    @Test
    void headerValue_withEqualMetricsAndMetadata_returnsRetainedValue() {
        UserAgentHeaderCache.Snapshot snapshot = snapshot();
        snapshot.retainHeaderValue(Arrays.asList("E", "N"), Arrays.asList(metadata("rb", "f")), NO_API_NAMES, "value");

        assertThat(snapshot.headerValue(new ArrayList<>(Arrays.asList("E", "N")), Arrays.asList(metadata("rb", "f")),
                                        NO_API_NAMES))
            .isEqualTo("value");
    }

    @Test
    void headerValue_withDifferentMetrics_returnsNull() {
        UserAgentHeaderCache.Snapshot snapshot = snapshot();
        snapshot.retainHeaderValue(Arrays.asList("E", "N"), null, NO_API_NAMES, "value");

        assertThat(snapshot.headerValue(Arrays.asList("E"), null, NO_API_NAMES)).isNull();
        assertThat(snapshot.headerValue(Arrays.asList("N", "E"), null, NO_API_NAMES)).isNull();
    }

    @Test
    void headerValue_withDifferentMetadata_returnsNull() {
        UserAgentHeaderCache.Snapshot snapshot = snapshot();
        snapshot.retainHeaderValue(Arrays.asList("E"), Arrays.asList(metadata("rb", "f")), NO_API_NAMES, "value");

        assertThat(snapshot.headerValue(Arrays.asList("E"), Arrays.asList(metadata("rb", "s")), NO_API_NAMES)).isNull();
        assertThat(snapshot.headerValue(Arrays.asList("E"), null, NO_API_NAMES)).isNull();
        assertThat(snapshot.headerValue(Arrays.asList("E"), Collections.emptyList(), NO_API_NAMES)).isNull();
    }

    @Test
    void headerValue_withEqualApiNames_returnsRetainedValue() {
        UserAgentHeaderCache.Snapshot snapshot = snapshot();
        snapshot.retainHeaderValue(Arrays.asList("E"), null, Arrays.asList(apiName("hll", "ddb-enh")), "value");

        assertThat(snapshot.headerValue(Arrays.asList("E"), null, Arrays.asList(apiName("hll", "ddb-enh"))))
            .isEqualTo("value");
    }

    @Test
    void headerValue_withDifferentApiNames_returnsNull() {
        UserAgentHeaderCache.Snapshot snapshot = snapshot();
        snapshot.retainHeaderValue(Arrays.asList("E"), null, Arrays.asList(apiName("hll", "ddb-enh")), "value");

        assertThat(snapshot.headerValue(Arrays.asList("E"), null, NO_API_NAMES)).isNull();
        assertThat(snapshot.headerValue(Arrays.asList("E"), null, Arrays.asList(apiName("hll", "s3Multipart")))).isNull();
        assertThat(snapshot.headerValue(Arrays.asList("E"), null,
                                        Arrays.asList(apiName("hll", "ddb-enh"), apiName("ft", "s3-transfer"))))
            .isNull();
    }

    @Test
    void retainHeaderValue_whenCallerChangesItsListsAfterwards_keepsTheRetainedKey() {
        UserAgentHeaderCache.Snapshot snapshot = snapshot();
        List<String> metrics = new ArrayList<>(Arrays.asList("E"));
        List<AdditionalMetadata> metadata = new ArrayList<>(Arrays.asList(metadata("rb", "f")));
        snapshot.retainHeaderValue(metrics, metadata, NO_API_NAMES, "value");

        metrics.add("N");
        metadata.clear();

        assertThat(snapshot.headerValue(Arrays.asList("E"), Arrays.asList(metadata("rb", "f")), NO_API_NAMES)).isEqualTo("value");
    }

    @Test
    void headerValue_withUpToMaxDistinctKeys_returnsEachRetainedValue() {
        UserAgentHeaderCache.Snapshot snapshot = snapshot();
        for (int i = 0; i < UserAgentHeaderCache.MAX_HEADER_VALUES; i++) {
            snapshot.retainHeaderValue(Arrays.asList("E", "m" + i), null, NO_API_NAMES, "value" + i);
        }

        for (int i = 0; i < UserAgentHeaderCache.MAX_HEADER_VALUES; i++) {
            assertThat(snapshot.headerValue(Arrays.asList("E", "m" + i), null, NO_API_NAMES)).isEqualTo("value" + i);
        }
    }

    @Test
    void retainHeaderValue_beyondMaxDistinctKeys_replacesTheOldestValue() {
        UserAgentHeaderCache.Snapshot snapshot = snapshot();
        for (int i = 0; i <= UserAgentHeaderCache.MAX_HEADER_VALUES; i++) {
            snapshot.retainHeaderValue(Arrays.asList("E", "m" + i), null, NO_API_NAMES, "value" + i);
        }

        assertThat(snapshot.headerValue(Arrays.asList("E", "m0"), null, NO_API_NAMES)).isNull();
        for (int i = 1; i <= UserAgentHeaderCache.MAX_HEADER_VALUES; i++) {
            assertThat(snapshot.headerValue(Arrays.asList("E", "m" + i), null, NO_API_NAMES)).isEqualTo("value" + i);
        }
    }

    @Test
    void headerValue_underConcurrentUse_returnsOnlyTheValueBuiltForTheKey() throws Exception {
        SdkClientConfiguration config = config(null, null);
        UserAgentHeaderCache cache = new UserAgentHeaderCache();
        int threads = 8;
        int keys = UserAgentHeaderCache.MAX_HEADER_VALUES + 2;
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int seed = t;
                results.add(executor.submit(() -> {
                    start.await();
                    int wrong = 0;
                    for (int i = 0; i < 20_000; i++) {
                        int key = (seed + i) % keys;
                        List<String> metrics = Arrays.asList("E", "m" + key);
                        UserAgentHeaderCache.Snapshot snapshot = cache.forConfiguration(config);
                        String value = snapshot.headerValue(metrics, null, NO_API_NAMES);
                        if (value == null) {
                            snapshot.retainHeaderValue(metrics, null, NO_API_NAMES, "value" + key);
                        } else if (!value.equals("value" + key)) {
                            wrong++;
                        }
                    }
                    return wrong;
                }));
            }
            for (Future<Integer> result : results) {
                assertThat(result.get(1, TimeUnit.MINUTES)).isZero();
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private static UserAgentHeaderCache.Snapshot snapshot() {
        SdkClientConfiguration config = config(null, null);
        return new UserAgentHeaderCache().forConfiguration(config);
    }

    private static ApiName apiName(String name, String version) {
        return ApiName.builder().name(name).version(version).build();
    }

    private static AdditionalMetadata metadata(String name, String value) {
        return AdditionalMetadata.builder().name(name).value(value).build();
    }

    private static SdkClientConfiguration config(String prefix, String suffix) {
        return SdkClientConfiguration.builder()
                                     .option(SdkClientOption.CLIENT_USER_AGENT, CLIENT_USER_AGENT)
                                     .option(SdkAdvancedClientOption.USER_AGENT_PREFIX, prefix)
                                     .option(SdkAdvancedClientOption.USER_AGENT_SUFFIX, suffix)
                                     .build();
    }
}
