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

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.SdkTestInternalApi;
import software.amazon.awssdk.metrics.MetricCategory;
import software.amazon.awssdk.metrics.MetricCollection;
import software.amazon.awssdk.metrics.MetricRecord;
import software.amazon.awssdk.metrics.SdkMetric;
import software.amazon.awssdk.metrics.publishers.emf.PropertiesFactory;
import software.amazon.awssdk.protocols.jsoncore.JsonWriter;
import software.amazon.awssdk.utils.Logger;
import software.amazon.awssdk.utils.MetricValueNormalizer;
import software.amazon.awssdk.utils.Validate;

/**
 * Converts {@link MetricCollection} into List of Amazon CloudWatch Embedded Metric Format (EMF) Strings.
 * <p>
 * This class is responsible for transforming {@link MetricCollection} into the EMF format required by CloudWatch.
 * It handles the conversion of different metric types and ensures the output conforms to EMF specifications.
 * </p>
 *
 *
 * @see <a href="https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/CloudWatch_Embedded_Metric_Format.html">
 *      CloudWatch Embedded Metric Format Specification</a>
 * @see EmfMetricConfiguration
 */
@SdkInternalApi
public class MetricEmfConverter {
    public static final String AWS_METADATA_KEY = "_aws";


    /**
     * EMF allows up to 100 elements in an array
     * <a href="https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/CloudWatch_Embedded_Metric_Format_Specification.html">...</a>
     */
    private static final int MAX_RECORD_SIZE = 100;

    /**
     * EMF allows up to 100 MetricDefinition objects in one emf string
     */
    private static final int MAX_METRIC_NUM = 100;

    private static final Logger logger = Logger.loggerFor(MetricEmfConverter.class);
    private final EmfMetricConfiguration config;
    private final boolean metricCategoriesContainsAll;
    private final Clock clock;
    private final PropertiesFactory propertiesFactory;

    @SdkTestInternalApi
    public MetricEmfConverter(EmfMetricConfiguration config, Clock clock) {
        this.config = config;
        this.clock = clock;
        this.metricCategoriesContainsAll = config.metricCategories().contains(MetricCategory.ALL);
        this.propertiesFactory = config.propertiesFactory();
    }

    public MetricEmfConverter(EmfMetricConfiguration config) {
        this(config, Clock.systemUTC());
    }

    /**
     * <p>
     * Convert SDK Metrics to EMF Format.
     * Transforms a collection of SDK metrics into CloudWatch's Embedded Metric Format (EMF).
     * The method processes standard SDK measurements and structures them according to
     * CloudWatch's EMF specification.
     * </p>
     * Example Output
     * @snippet
     * {
     *   "_aws": {
     *     "Timestamp": 1672963200,
     *     "CloudWatchMetrics": [{
     *       "Namespace": "AwsSdk/JavaSdk2",
     *       "Dimensions": [["ServiceId"]],
     *       "Metrics": [{
     *         "Name": "AvailableConcurrency",
     *       }]
     *     }]
     *   },
     *   "ServiceId": "DynamoDB",
     *   "AvailableConcurrency": 5
     * }
     *
     * @param metricCollection Collection of SDK metrics to be converted
     * @return List of EMF-formatted metrics ready for CloudWatch
     */
    public List<String> convertMetricCollectionToEmf(MetricCollection metricCollection) {
        Map<SdkMetric<?>, List<MetricRecord<?>>> aggregatedMetrics = new HashMap<>();
        Map<SdkMetric<?>, List<MetricRecord<?>>> dimensions = new LinkedHashMap<>();

        // Process metrics using level-order traversal
        Queue<MetricCollection> queue = new LinkedList<>();
        if (!queue.offer(metricCollection)) {
            logger.warn(() -> "failed to add metricCollection to the queue");
        }

        while (!queue.isEmpty()) {
            MetricCollection current = queue.poll();

            current.stream().forEach(metricRecord -> {
                SdkMetric<?> metric = metricRecord.metric();
                if (isDimension(metric)) {
                    if (config.dimensionSets() == null || metricRecord.value() != null) {
                        dimensions.computeIfAbsent(metric, k -> new ArrayList<>()).add(metricRecord);
                    }
                } else if (shouldReport(metricRecord)) {
                    aggregatedMetrics.computeIfAbsent(metric, k -> new ArrayList<>())
                                     .add(metricRecord);
                }

            });

            if (current.children() != null) {
                queue.addAll(current.children());
            }
        }

        Map<String, String> properties = resolveProperties(metricCollection);
        return createEmfStrings(aggregatedMetrics, dimensions, properties);
    }

    private Map<String, String> resolveProperties(MetricCollection metricCollection) {
        try {
            Map<String, String> result = propertiesFactory.create(metricCollection);
            return result == null ? Collections.emptyMap() : result;
        } catch (Exception e) {
            logger.warn(() -> "Properties factory threw an exception, publishing without custom properties", e);
            return Collections.emptyMap();
        }
    }

    /**
     * Processes and normalizes metric values for EMF formatting.
     * The method handles various input types and normalizes them according to EMF requirements:
     * Value Conversion Rules:
     * <ul>
     *   <li>Numbers (Integer, Long, Double, etc.) are converted to their native numeric format</li>
     *   <li>Duration values are converted to milliseconds</li>
     *   <li>Date/Time values are converted to epoch milliseconds</li>
     *   <li>Null values are omitted from the output</li>
     *   <li>Boolean values are converted to 1 (true) or 0 (false)</li>
     *   <li>Non-Dimension metrics with non-numeric values are omitted from the output</li>
     * </ul>
     *
     * @param mRecord The metric record to process
     */
    private void processAndWriteValue(JsonWriter jsonWriter, MetricRecord<?> mRecord) {
        Object value = mRecord.value();
        Class<?> valueClass = mRecord.metric().valueClass();

        if (value == null) {
            return;
        }

        if (Boolean.class.isAssignableFrom(valueClass)) {
            jsonWriter.writeValue(value.equals(true) ? 1.0 : 0.0);
            return;
        }

        if (Duration.class.isAssignableFrom(valueClass)) {
            Duration duration = (Duration) value;
            double millisValue = duration.toMillis();
            jsonWriter.writeValue(millisValue);
            return;
        }

        if (Double.class.isAssignableFrom(valueClass)) {
            jsonWriter.writeValue(MetricValueNormalizer.normalize((Double) value));
            return;
        }

        if (Integer.class.isAssignableFrom(valueClass)) {
            jsonWriter.writeValue((Integer) value);
        }

        if (Long.class.isAssignableFrom(valueClass)) {
            jsonWriter.writeValue((Long) value);
        }
    }

    private List<String> createEmfStrings(Map<SdkMetric<?>, List<MetricRecord<?>>> aggregatedMetrics,
                                          Map<SdkMetric<?>, List<MetricRecord<?>>> dimensions,
                                          Map<String, String> properties) {
        Set<Set<String>> dimensionSets = resolveDimensionSets(dimensions.keySet());
        List<String> emfStrings = new ArrayList<>();
        Map<SdkMetric<?>, List<MetricRecord<?>>> currentMetricBatch = new HashMap<>();

        // The original API counts dimensions once towards the batch limit. Include them up front so
        // a dimension cannot spill into a final batch without any metric definitions.
        if (config.dimensionSets() == null && dimensions.size() < MAX_METRIC_NUM) {
            currentMetricBatch.putAll(dimensions);
        }

        for (Map.Entry<SdkMetric<?>, List<MetricRecord<?>>> entry : aggregatedMetrics.entrySet()) {
            SdkMetric<?> metric = entry.getKey();
            List<MetricRecord<?>> records = entry.getValue();
            int size = records.size();
            if (records.size() > MAX_RECORD_SIZE) {
                records = records.subList(0, MAX_RECORD_SIZE);
                logger.warn(() -> String.format("Some AWS SDK client-side metric data have been dropped because it exceeds the "
                                                + "cloudwatch requirements. "
                                                + "There are %d values for metric %s", size, metric.name()));
            }

            if (currentMetricBatch.size() == MAX_METRIC_NUM) {
                currentMetricBatch.putAll(dimensions);
                emfStrings.add(createEmfString(currentMetricBatch, properties, dimensionSets));
                currentMetricBatch = new HashMap<>();
            }

            currentMetricBatch.put(metric, records);
        }

        currentMetricBatch.putAll(dimensions);
        emfStrings.add(createEmfString(currentMetricBatch, properties, dimensionSets));

        return emfStrings;
    }


    private Set<Set<String>> resolveDimensionSets(Set<SdkMetric<?>> available) {
        Set<Set<String>> result = new LinkedHashSet<>();
        if (config.dimensionSets() == null) {
            // Preserve the encounter order of dimensions for the original single-set API.
            Set<String> names = new LinkedHashSet<>();
            available.forEach(metric -> names.add(metric.name()));
            result.add(names);
        } else {
            for (Set<SdkMetric<String>> configured : config.dimensionSets()) {
                Set<String> names = new LinkedHashSet<>();
                for (SdkMetric<String> metric : configured) {
                    if (available.contains(metric)) {
                        names.add(metric.name());
                    }
                }
                result.add(names);
            }
        }
        return result;
    }

    private String createEmfString(Map<SdkMetric<?>, List<MetricRecord<?>>> metrics,
                                   Map<String, String> properties, Set<Set<String>> dimensionSets) {
        JsonWriter jsonWriter = JsonWriter.create();
        jsonWriter.writeStartObject();

        writeAwsObject(jsonWriter, metrics.keySet(), dimensionSets);
        writeMetricValues(jsonWriter, metrics);
        writeCustomProperties(jsonWriter, properties, metrics.keySet());

        jsonWriter.writeEndObject();

        return new String(jsonWriter.getBytes(), StandardCharsets.UTF_8);

    }

    private void writeCustomProperties(JsonWriter jsonWriter, Map<String, String> properties,
                                        Set<SdkMetric<?>> metrics) {
        if (properties.isEmpty()) {
            return;
        }
        Set<String> reservedKeys = new HashSet<>();
        reservedKeys.add(AWS_METADATA_KEY);
        for (SdkMetric<?> metric : metrics) {
            reservedKeys.add(metric.name());
        }
        for (Map.Entry<String, String> entry : properties.entrySet()) {
            if (!reservedKeys.contains(entry.getKey())) {
                jsonWriter.writeFieldName(entry.getKey());
                jsonWriter.writeValue(entry.getValue());
            }
        }
    }

    private void writeAwsObject(JsonWriter jsonWriter, Set<SdkMetric<?>> metricNames,
                                Set<Set<String>> dimensionSets) {
        jsonWriter.writeFieldName(AWS_METADATA_KEY);
        jsonWriter.writeStartObject();

        jsonWriter.writeFieldName("Timestamp");
        jsonWriter.writeValue(clock.instant().toEpochMilli());

        jsonWriter.writeFieldName("LogGroupName");
        jsonWriter.writeValue(config.logGroupName());

        writeCloudWatchMetricsArray(jsonWriter, metricNames, dimensionSets);
        jsonWriter.writeEndObject();
    }

    private void writeCloudWatchMetricsArray(JsonWriter jsonWriter, Set<SdkMetric<?>> metricNames,
                                             Set<Set<String>> dimensionSets) {
        jsonWriter.writeFieldName("CloudWatchMetrics");
        jsonWriter.writeStartArray();

        writeCloudWatchMetricsObjects(jsonWriter, metricNames, dimensionSets);
        jsonWriter.writeEndArray();
    }

    private void writeCloudWatchMetricsObjects(JsonWriter jsonWriter, Set<SdkMetric<?>> metricNames,
                                               Set<Set<String>> dimensionSets) {
        jsonWriter.writeStartObject();
        jsonWriter.writeFieldName("Namespace");
        jsonWriter.writeValue(config.namespace());

        writeDimensionSetArray(jsonWriter, dimensionSets);

        writeMetricDefinitionArray(jsonWriter, metricNames);
        jsonWriter.writeEndObject();
    }

    private void writeDimensionSetArray(JsonWriter jsonWriter, Set<Set<String>> dimensionSets) {
        jsonWriter.writeFieldName("Dimensions");
        jsonWriter.writeStartArray();
        for (Set<String> dimensions : dimensionSets) {
            jsonWriter.writeStartArray();
            for (String dimension : dimensions) {
                jsonWriter.writeValue(dimension);
            }
            jsonWriter.writeEndArray();
        }
        jsonWriter.writeEndArray();
    }

    private void writeMetricDefinitionArray(JsonWriter jsonWriter,  Set<SdkMetric<?>> metricNames) {
        jsonWriter.writeFieldName("Metrics");
        jsonWriter.writeStartArray();

        metricNames.forEach(sdkMetric -> writeMetricDefinition(jsonWriter, sdkMetric));

        jsonWriter.writeEndArray();
    }

    private void writeMetricDefinition(JsonWriter jsonWriter, SdkMetric<?> sdkMetric) {
        if (!isNumericMetric(sdkMetric)) {
            return;
        }

        jsonWriter.writeStartObject();
        jsonWriter.writeFieldName("Name");
        jsonWriter.writeValue(sdkMetric.name());

        String unit = getMetricUnit(sdkMetric.valueClass());
        if (unit != null) {
            jsonWriter.writeFieldName("Unit");
            jsonWriter.writeValue(unit);
        }

        jsonWriter.writeEndObject();
    }

    private void writeMetricValues(JsonWriter jsonWriter, Map<SdkMetric<?>, List<MetricRecord<?>>> metrics) {
        metrics.forEach((metric, records) -> {
            if (isDimension(metric)) {
                writeDimensionValue(jsonWriter, metric, records);
            } else {
                writeMetricRecord(jsonWriter, metric, records);
            }
        });
    }

    private void writeDimensionValue(JsonWriter jsonWriter, SdkMetric<?> metric, List<MetricRecord<?>> records) {
        Validate.validState(records.size() == 1 && String.class.isAssignableFrom(metric.valueClass()),
                            "Metric (%s) is configured as a dimension, and the value must be a single string",
                            metric.name());

        jsonWriter.writeFieldName(metric.name());
        jsonWriter.writeValue((String) records.get(0).value());
    }

    private void writeMetricRecord(JsonWriter jsonWriter, SdkMetric<?> metric, List<MetricRecord<?>> records) {
        if (!isNumericMetric(metric)) {
            return;
        }

        jsonWriter.writeFieldName(metric.name());

        if (records.size() == 1) {
            processAndWriteValue(jsonWriter, records.get(0));
        } else {
            writeMetricArray(jsonWriter, records);
        }
    }

    private boolean isNumericMetric(SdkMetric<?> metric) {
        return Integer.class.isAssignableFrom(metric.valueClass())
               || Boolean.class.isAssignableFrom(metric.valueClass())
               || Long.class.isAssignableFrom(metric.valueClass())
               || Duration.class.isAssignableFrom(metric.valueClass())
               || Double.class.isAssignableFrom(metric.valueClass());
    }


    private void writeMetricArray(JsonWriter jsonWriter, List<MetricRecord<?>> records) {
        jsonWriter.writeStartArray();
        for (MetricRecord<?> mRecord : records) {
            processAndWriteValue(jsonWriter, mRecord);
        }
        jsonWriter.writeEndArray();
    }


    private boolean isDimension(SdkMetric<?> metric) {
        return config.dimensions().contains(metric);
    }


    private String getMetricUnit(Class<?> type) {
        if (Duration.class.isAssignableFrom(type)) {
            return "Milliseconds";
        }
        return null;
    }

    private boolean shouldReport(MetricRecord<?> metricRecord) {
        return isSupportedCategory(metricRecord) && isSupportedLevel(metricRecord);
    }

    private boolean isSupportedCategory(MetricRecord<?> metricRecord) {
        return metricCategoriesContainsAll ||
               metricRecord.metric()
                           .categories()
                           .stream()
                           .anyMatch(config.metricCategories()::contains);
    }

    private boolean isSupportedLevel(MetricRecord<?> metricRecord) {
        return config.metricLevel().includesLevel(metricRecord.metric().level());
    }
}
