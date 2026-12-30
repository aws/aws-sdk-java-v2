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

package software.amazon.awssdk.s3.mockserver.testarchive;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.params.provider.Arguments;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ClientKind;
import software.amazon.awssdk.s3.mockserver.client.feature.Category;
import software.amazon.awssdk.s3.mockserver.client.feature.CategoryGroup;
import software.amazon.awssdk.s3.mockserver.client.feature.Feature;
import software.amazon.awssdk.s3.mockserver.client.feature.advanced.DisableHostPrefixInjectionFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.AccelerateFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.ChecksumCalculationFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.ClientRegionFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.CrossRegionAccessFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.DefaultsModeFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.DualstackFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.FipsFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.MultiRegionAccessPointsFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.PathStyleFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.ResponseChecksumValidationFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.S3ExpressSessionAuthFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.UseArnRegionFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.crt.MinimumPartSizeFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.crt.TargetThroughputFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.deprecated.DeprecatedAccelerateFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.deprecated.DeprecatedChecksumValidationFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.deprecated.DeprecatedDualstackFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.deprecated.DeprecatedMultiRegionFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.deprecated.DeprecatedPathStyleFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.deprecated.DeprecatedUseArnRegionFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.override.ApiCallAttemptTimeoutFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.override.ApiCallTimeoutFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.override.AppIdFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.override.CompressionFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.override.RetryModeFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.serviceconfig.ChunkedEncodingFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.serviceconfig.ExpectContinueFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.serviceconfig.ExpectContinueThresholdFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.S3Client;

public final class Sweep {

    public static final String ROW = "{0}";

    static final List<Feature<?>> KNOWN_FEATURES = Collections.unmodifiableList(Arrays.asList(
            new HttpClientFeature(),
            new MultipartFeature(),
            new RetryFeature(),
            new ChecksumCalculationFeature(),
            new TargetThroughputFeature(),
            new MinimumPartSizeFeature(),
            new AccelerateFeature(),
            new PathStyleFeature(),
            new UseArnRegionFeature(),
            new MultiRegionAccessPointsFeature(),
            new CrossRegionAccessFeature(),
            new S3ExpressSessionAuthFeature(),
            new DualstackFeature(),
            new FipsFeature(),
            new DefaultsModeFeature(),
            new ResponseChecksumValidationFeature(),
            new ChunkedEncodingFeature(),
            new ExpectContinueFeature(),
            new ExpectContinueThresholdFeature(),
            new RetryModeFeature(),
            new ApiCallTimeoutFeature(),
            new ApiCallAttemptTimeoutFeature(),
            new CompressionFeature(),
            new AppIdFeature(),
            new DisableHostPrefixInjectionFeature(),
            new DeprecatedAccelerateFeature(),
            new DeprecatedPathStyleFeature(),
            new DeprecatedDualstackFeature(),
            new DeprecatedUseArnRegionFeature(),
            new DeprecatedMultiRegionFeature(),
            new DeprecatedChecksumValidationFeature(),
            new ClientRegionFeature()));

    private final boolean collapseKindMismatches;

    private final Map<Class<?>, List<Category<?>>> selected = new LinkedHashMap<>();

    private final Set<Class<?>> pairwise = new LinkedHashSet<>();

    private final List<Dimension<?>> dimensions = new ArrayList<>();

    private Sweep(boolean collapseKindMismatches) {
        this.collapseKindMismatches = collapseKindMismatches;
    }

    public static Sweep clients() {
        return new Sweep(true);
    }

    public static Sweep buildOutcomes() {
        return new Sweep(false);
    }

    public Sweep feature(Class<? extends Feature<?>> feature) {
        return select(feature, new ArrayList<>(known(feature).allCategories()));
    }

    @SafeVarargs
    public final Sweep feature(Class<? extends Feature<?>> feature, Class<? extends Category<?>>... values) {
        known(feature);
        if (values.length == 0) {
            throw new IllegalArgumentException("feature(" + feature.getSimpleName()
                    + ", values) lists no value; feature(" + feature.getSimpleName() + ") sweeps all of them");
        }
        List<Category<?>> categories = new ArrayList<>();
        for (Class<? extends Category<?>> value : values) {
            categories.add(instantiate(value));
        }
        return select(feature, categories);
    }

    public Sweep group(Class<? extends Feature<?>> feature, Class<? extends CategoryGroup<?>> group) {
        known(feature);
        return select(feature, new ArrayList<>(instantiate(group).categories()));
    }

    @SafeVarargs
    public final Sweep pairwise(Class<? extends Feature<?>>... features) {
        if (features.length == 0) {
            throw new IllegalArgumentException("pairwise() names no feature");
        }
        for (Class<? extends Feature<?>> feature : features) {
            known(feature);
            refuseNamedTwice(feature);
            pairwise.add(feature);
        }
        return this;
    }

    public Sweep with(Dimension<?> dimension) {
        Objects.requireNonNull(dimension, "with(null): a dimension is required");
        for (Dimension<?> existing : dimensions) {
            if (existing.label().equals(dimension.label())) {
                throw new IllegalStateException("dimension " + dimension.label() + " is added twice");
            }
        }
        dimensions.add(dimension);
        return this;
    }

    public Stream<Arguments> arguments() {
        List<Arguments> rows = new ArrayList<>();
        for (ClientConfig config : configs()) {
            cross(config, 0, new ArrayList<>(), new StringBuilder(config.describe()), rows);
        }
        return rows.stream();
    }

    private void cross(ClientConfig config, int index, List<Object> chosen, StringBuilder name, List<Arguments> rows) {
        if (index == dimensions.size()) {
            List<Object> values = new ArrayList<>();
            values.add(Named.of(name.toString(), config));
            values.addAll(chosen);
            rows.add(Arguments.of(values.toArray()));
            return;
        }
        crossOne(dimensions.get(index), config, index, chosen, name, rows);
    }

    private <T> void crossOne(Dimension<T> dimension, ClientConfig config, int index, List<Object> chosen,
                              StringBuilder name, List<Arguments> rows) {
        boolean named = dimension.values().size() > 1;
        for (T value : dimension.values()) {
            int length = name.length();
            if (named) {
                name.append(", ").append(dimension.label()).append('=').append(dimension.name(value));
            }
            chosen.add(value);
            cross(config, index + 1, chosen, name, rows);
            chosen.remove(chosen.size() - 1);
            name.setLength(length);
        }
    }

    public List<ClientConfig> configs() {
        List<PairwiseCombiner.Axis> crossed = new ArrayList<>();
        List<PairwiseCombiner.Axis> pairwiseAxes = new ArrayList<>();
        for (Feature<?> feature : KNOWN_FEATURES) {
            Category<?> fallback = feature.defaultCategory(S3Client.class);
            List<Category<?>> categories = selected.get(feature.getClass());
            if (pairwise.contains(feature.getClass())) {
                pairwiseAxes.add(new PairwiseCombiner.Axis(feature, new ArrayList<>(feature.allCategories()), fallback));
            } else if (categories != null || feature instanceof HttpClientFeature || pairwise.isEmpty()) {
                crossed.add(new PairwiseCombiner.Axis(feature,
                        categories != null ? categories : Collections.<Category<?>>singletonList(fallback), fallback));
            } else {
                pairwiseAxes.add(new PairwiseCombiner.Axis(feature, Collections.<Category<?>>singletonList(fallback), fallback));
            }
        }
        List<ClientConfig> combined = pairwise.isEmpty()
                ? PairwiseCombiner.cartesian(crossed)
                : PairwiseCombiner.combine(crossed, pairwiseAxes);
        List<ClientConfig> rows = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (ClientConfig config : combined) {
            ClientConfig resolved = collapseKindMismatches ? filterToKind(config) : config;
            if (seen.add(resolved.describe())) {
                rows.add(resolved);
            }
        }
        return rows;
    }

    private Sweep select(Class<? extends Feature<?>> feature, List<Category<?>> categories) {
        refuseNamedTwice(feature);
        selected.put(feature, categories);
        return this;
    }

    private void refuseNamedTwice(Class<? extends Feature<?>> feature) {
        if (selected.containsKey(feature) || pairwise.contains(feature)) {
            throw new IllegalStateException(feature.getSimpleName() + " is named twice in one sweep");
        }
    }

    private static Feature<?> known(Class<? extends Feature<?>> feature) {
        for (Feature<?> known : KNOWN_FEATURES) {
            if (known.getClass() == feature) {
                return known;
            }
        }
        throw new IllegalArgumentException(feature.getName() + " is not one of Sweep.KNOWN_FEATURES");
    }

    static ClientConfig filterToKind(ClientConfig config) {
        ClientKind kind = config.kind();
        Map<Feature<?>, Category<?>> kept = new LinkedHashMap<>();
        boolean changed = false;
        for (Map.Entry<Feature<?>, Category<?>> entry : config.entries().entrySet()) {
            Feature<?> feature = entry.getKey();
            if (feature.supportedKinds().contains(kind)) {
                kept.put(feature, entry.getValue());
            } else {
                kept.put(feature, feature.defaultCategory(kind == ClientKind.SYNC ? S3Client.class : S3AsyncClient.class));
                changed = true;
            }
        }
        return changed ? new ClientConfig(kept) : config;
    }

    static <T> T instantiate(Class<T> type) {
        try {
            return type.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot instantiate " + type.getName()
                    + " (needs a public no-arg constructor)", e);
        }
    }
}
