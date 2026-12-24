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

package software.amazon.awssdk.metrics.publishers.emf.internal;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.core.metrics.CoreMetric;
import software.amazon.awssdk.metrics.MetricCategory;
import software.amazon.awssdk.metrics.MetricLevel;
import software.amazon.awssdk.metrics.SdkMetric;
import software.amazon.awssdk.metrics.publishers.emf.PropertiesFactory;
import software.amazon.awssdk.utils.Validate;
import software.amazon.awssdk.utils.internal.SystemSettingUtils;

@SdkInternalApi
public final class EmfMetricConfiguration {
    private static final String DEFAULT_NAMESPACE = "AwsSdk/JavaSdk2";
    private static final Set<SdkMetric<String>> DEFAULT_DIMENSIONS = Stream.of(CoreMetric.SERVICE_ID,
                                                                               CoreMetric.OPERATION_NAME)
                                                                           .collect(Collectors.toSet());
    private static final Set<MetricCategory> DEFAULT_CATEGORIES = Collections.singleton(MetricCategory.ALL);
    private static final MetricLevel DEFAULT_METRIC_LEVEL = MetricLevel.INFO;

    private final String namespace;
    private final String logGroupName;
    private final Set<SdkMetric<String>> dimensions;
    private final List<Set<SdkMetric<String>>> dimensionSets;
    private final Collection<MetricCategory> metricCategories;
    private final MetricLevel metricLevel;
    private final PropertiesFactory propertiesFactory;

    private EmfMetricConfiguration(Builder builder) {
        this.namespace = builder.namespace == null ? DEFAULT_NAMESPACE : builder.namespace;
        this.logGroupName = Validate.paramNotNull(resolveLogGroupName(builder), "logGroupName");
        this.dimensionSets = builder.dimensionSets;
        if (dimensionSets == null) {
            this.dimensions = builder.dimensions == null ? DEFAULT_DIMENSIONS : new HashSet<>(builder.dimensions);
        } else {
            this.dimensions = dimensionSets.stream().flatMap(Collection::stream).collect(Collectors.toSet());
        }
        this.metricCategories = builder.metricCategories == null ? DEFAULT_CATEGORIES : new HashSet<>(builder.metricCategories);
        this.metricLevel = builder.metricLevel == null ? DEFAULT_METRIC_LEVEL : builder.metricLevel;
        this.propertiesFactory = builder.propertiesFactory == null
            ? mc -> Collections.emptyMap()
            : builder.propertiesFactory;
    }


    public static class Builder {
        private String namespace;
        private String logGroupName;
        private Collection<SdkMetric<String>> dimensions;
        private List<Set<SdkMetric<String>>> dimensionSets;
        private Collection<MetricCategory> metricCategories;
        private MetricLevel metricLevel;
        private PropertiesFactory propertiesFactory;

        public Builder namespace(String namespace) {
            this.namespace = namespace;
            return this;
        }

        public Builder logGroupName(String logGroupName) {
            this.logGroupName = logGroupName;
            return this;
        }

        public Builder dimensions(Collection<SdkMetric<String>> dimensions) {
            this.dimensions = dimensions;
            return this;
        }

        public Builder dimensionSets(List<Set<SdkMetric<String>>> dimensionSets) {
            this.dimensionSets = dimensionSets;
            return this;
        }

        public Builder metricCategories(Collection<MetricCategory> metricCategories) {
            this.metricCategories = metricCategories;
            return this;
        }

        public Builder metricLevel(MetricLevel metricLevel) {
            this.metricLevel = metricLevel;
            return this;
        }

        public Builder propertiesFactory(PropertiesFactory propertiesFactory) {
            this.propertiesFactory = propertiesFactory;
            return this;
        }

        public EmfMetricConfiguration build() {
            return new EmfMetricConfiguration(this);
        }
    }

    public String namespace() {
        return namespace;
    }

    public String logGroupName() {
        return logGroupName;
    }

    public Collection<SdkMetric<String>> dimensions() {
        return dimensions;
    }

    public List<Set<SdkMetric<String>>> dimensionSets() {
        return dimensionSets;
    }

    public Collection<MetricCategory> metricCategories() {
        return metricCategories;
    }

    public MetricLevel metricLevel() {
        return metricLevel;
    }

    public PropertiesFactory propertiesFactory() {
        return propertiesFactory;
    }

    private String resolveLogGroupName(Builder builder) {
        return builder.logGroupName != null ? builder.logGroupName :
               SystemSettingUtils.resolveEnvironmentVariable("AWS_LAMBDA_LOG_GROUP_NAME").orElse(null);
    }

}

