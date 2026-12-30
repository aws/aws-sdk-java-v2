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

package software.amazon.awssdk.metrics.publishers.emf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.metrics.CoreMetric;
import software.amazon.awssdk.http.HttpMetric;
import software.amazon.awssdk.metrics.MetricCategory;
import software.amazon.awssdk.metrics.MetricCollector;
import software.amazon.awssdk.metrics.MetricLevel;
import software.amazon.awssdk.metrics.SdkMetric;
import software.amazon.awssdk.testutils.LogCaptor;
import software.amazon.awssdk.utils.internal.SystemSettingUtilsTestBackdoor;


public class EmfMetricLoggingPublisherTest extends LogCaptor.LogCaptorTestBase{

    private EmfMetricLoggingPublisher.Builder publisherBuilder;


    @BeforeEach
    void setUp() {
        publisherBuilder = EmfMetricLoggingPublisher.builder();
    }

    @Test
    void publish_overlappingDimensionSets_repeatsDimensionsInEveryBatch() throws Exception {
        List<SdkMetric<String>> service = new ArrayList<>(Collections.singletonList(CoreMetric.SERVICE_ID));
        EmfMetricLoggingPublisher publisher = publisherBuilder.logGroupName("test")
            .dimensions(HttpMetric.HTTP_CLIENT_NAME)
            .dimensionSets(Arrays.asList(service, Arrays.asList(CoreMetric.SERVICE_ID, CoreMetric.OPERATION_NAME)))
            .metricCategories(MetricCategory.HTTP_CLIENT)
            .propertiesFactory(mc -> Collections.singletonMap("ServiceId", "ignored"))
            .build();
        service.clear();

        MetricCollector collector = MetricCollector.create("test");
        collector.reportMetric(CoreMetric.SERVICE_ID, "DynamoDB");
        collector.reportMetric(CoreMetric.OPERATION_NAME, "Query");
        for (int i = 0; i < 101; i++) {
            SdkMetric<Integer> count = SdkMetric.create("Count" + i, Integer.class, MetricLevel.INFO, MetricCategory.HTTP_CLIENT);
            collector.reportMetric(count, i);
        }
        publisher.publish(collector.collect());

        List<JsonNode> logs = emfLogs();
        assertThat(logs).hasSize(2);
        for (JsonNode log : logs) {
            assertThat(log.at("/_aws/CloudWatchMetrics/0/Dimensions").toString())
                .isEqualTo("[[\"ServiceId\"],[\"ServiceId\",\"OperationName\"]]");
            assertThat(log.get("ServiceId").asText()).isEqualTo("DynamoDB");
            assertThat(log.get("OperationName").asText()).isEqualTo("Query");
        }
        assertThat(logs.get(0).at("/_aws/CloudWatchMetrics/0/Metrics").size()).isEqualTo(100);
        assertThat(logs.get(1).at("/_aws/CloudWatchMetrics/0/Metrics").size()).isEqualTo(1);
    }

    @Test
    void publish_missingDimensions_deduplicatesSetsForEachCollection() throws Exception {
        EmfMetricLoggingPublisher publisher = publisherBuilder.logGroupName("test")
            .dimensionSets(Arrays.asList(Collections.singletonList(CoreMetric.SERVICE_ID),
                                         Arrays.asList(CoreMetric.OPERATION_NAME, CoreMetric.SERVICE_ID)))
            .build();
        MetricCollector first = MetricCollector.create("first");
        first.reportMetric(CoreMetric.OPERATION_NAME, "Query");
        first.reportMetric(CoreMetric.SERVICE_ID, "DynamoDB");
        publisher.publish(first.collect());
        MetricCollector second = MetricCollector.create("second");
        second.reportMetric(CoreMetric.SERVICE_ID, "S3");
        publisher.publish(second.collect());

        List<JsonNode> logs = emfLogs();
        assertThat(logs).hasSize(2);
        assertThat(logs.get(0).at("/_aws/CloudWatchMetrics/0/Dimensions").size()).isEqualTo(2);
        assertThat(logs.get(1).at("/_aws/CloudWatchMetrics/0/Dimensions").toString()).isEqualTo("[[\"ServiceId\"]]");
        assertThat(logs.get(1).has("OperationName")).isFalse();
    }

    @Test
    void publish_dimensionsAfterDimensionSets_replacesAllSets() throws Exception {
        EmfMetricLoggingPublisher publisher = publisherBuilder.logGroupName("test")
            .dimensionSets(Arrays.asList(Collections.emptyList(), Collections.singletonList(CoreMetric.SERVICE_ID)))
            .dimensions(CoreMetric.OPERATION_NAME)
            .build();
        MetricCollector collector = MetricCollector.create("test");
        collector.reportMetric(CoreMetric.SERVICE_ID, "DynamoDB");
        collector.reportMetric(CoreMetric.OPERATION_NAME, "Query");
        publisher.publish(collector.collect());

        assertThat(emfLogs().get(0).at("/_aws/CloudWatchMetrics/0/Dimensions").toString())
            .isEqualTo("[[\"OperationName\"]]");
    }

    @Test
    void dimensionSets_emptyCollection_rejected() {
        assertThatThrownBy(() -> publisherBuilder.dimensionSets(Collections.emptyList()))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("dimensionSets");
    }

    @Test
    void publish_emptySetAndRepeatedDimensions_includesOneAggregateAndOneServiceSet() throws Exception {
        EmfMetricLoggingPublisher publisher = publisherBuilder.logGroupName("test")
            .dimensionSets(Arrays.asList(Collections.emptyList(),
                                         Arrays.asList(CoreMetric.SERVICE_ID, CoreMetric.SERVICE_ID),
                                         Collections.singletonList(CoreMetric.SERVICE_ID)))
            .build();
        MetricCollector collector = MetricCollector.create("test");
        collector.reportMetric(CoreMetric.SERVICE_ID, "S3");
        publisher.publish(collector.collect());

        assertThat(emfLogs().get(0).at("/_aws/CloudWatchMetrics/0/Dimensions").toString())
            .isEqualTo("[[],[\"ServiceId\"]]");
    }

    @Test
    void dimensionSets_moreThanThirtyDistinctKeysInOneSet_rejected() {
        List<SdkMetric<String>> dimensions = new ArrayList<>();
        for (int i = 0; i < 31; i++) {
            dimensions.add(SdkMetric.create("Dimension" + i, String.class, MetricLevel.INFO, MetricCategory.CORE));
        }
        assertThatThrownBy(() -> publisherBuilder.dimensionSets(Collections.singletonList(dimensions)))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("30");
    }

    @Test
    void publish_nullDimension_omitsKeyAndValue() throws Exception {
        EmfMetricLoggingPublisher publisher = publisherBuilder.logGroupName("test")
            .dimensionSets(Arrays.asList(Collections.singletonList(CoreMetric.SERVICE_ID),
                                         Arrays.asList(CoreMetric.SERVICE_ID, CoreMetric.OPERATION_NAME)))
            .build();
        MetricCollector collector = MetricCollector.create("test");
        collector.reportMetric(CoreMetric.SERVICE_ID, "S3");
        collector.reportMetric(CoreMetric.OPERATION_NAME, null);
        collector.reportMetric(HttpMetric.AVAILABLE_CONCURRENCY, 5);
        publisher.publish(collector.collect());

        JsonNode log = emfLogs().get(0);
        assertThat(log.at("/_aws/CloudWatchMetrics/0/Dimensions").toString()).isEqualTo("[[\"ServiceId\"]]");
        assertThat(log.has("OperationName")).isFalse();
    }

    @Test
    void publish_defaultDimensions_preservesExistingBatchBoundaries() throws Exception {
        EmfMetricLoggingPublisher publisher = publisherBuilder.logGroupName("test").build();
        MetricCollector collector = MetricCollector.create("test");
        collector.reportMetric(CoreMetric.SERVICE_ID, "S3");
        for (int i = 0; i < 100; i++) {
            SdkMetric<Integer> count = SdkMetric.create("LegacyCount" + i, Integer.class, MetricLevel.INFO, MetricCategory.CORE);
            collector.reportMetric(count, i);
        }
        publisher.publish(collector.collect());

        List<JsonNode> logs = emfLogs();
        assertThat(logs).hasSize(2);
        for (JsonNode log : logs) {
            assertThat(log.get("ServiceId").asText()).isEqualTo("S3");
            assertThat(log.at("/_aws/CloudWatchMetrics/0/Metrics").size()).isPositive();
        }
    }

    @Test
    void dimensionSets_reservedMetadataName_rejected() {
        SdkMetric<String> reserved = SdkMetric.create("_aws", String.class, MetricLevel.INFO, MetricCategory.CORE);
        assertThatThrownBy(() -> publisherBuilder.dimensionSets(Collections.singletonList(Collections.singletonList(reserved))))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("_aws");
    }

    private List<JsonNode> emfLogs() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        List<JsonNode> logs = new ArrayList<>();
        for (LogEvent event : loggedEvents()) {
            String message = event.getMessage().getFormattedMessage();
            if (event.getLevel() == Level.INFO && message.contains("\"_aws\":{")) {
                logs.add(mapper.readTree(message));
            }
        }
        return logs;
    }

    @Test
    void Publish_noLogGroupName_throwException() {
        assertThatThrownBy(() -> {
            EmfMetricLoggingPublisher publisher = publisherBuilder.build();
            publisher.publish(null);
        })
            .isInstanceOf(NullPointerException.class)
            .hasMessage("logGroupName must not be null.");
    }

    @Test
    void Publish_noLogGroupNameInLambda_defaultLogGroupName() {
        SystemSettingUtilsTestBackdoor.addEnvironmentVariableOverride("AWS_LAMBDA_LOG_GROUP_NAME", "/aws/lambda/testFunction");
        EmfMetricLoggingPublisher publisher = publisherBuilder.build();
        MetricCollector metricCollector = MetricCollector.create("test");
        publisher.publish(metricCollector.collect());
        assertThat(loggedEvents()).hasSize(2);
        assertThat(loggedEvents().get(1).toString()).contains("/aws/lambda/testFunction");
        SystemSettingUtilsTestBackdoor.clearEnvironmentVariableOverrides();
    }

    @Test
    void Publish_nullMetrics() {
        EmfMetricLoggingPublisher publisher = publisherBuilder.logGroupName("/aws/lambda/emfMetricTest").build();
        publisher.publish(null);
        assertThat(loggedEvents()).hasSize(1);
    }

    @Test
    void Publish_metricCollectionWithChild() {
        EmfMetricLoggingPublisher publisher = publisherBuilder.dimensions(HttpMetric.HTTP_CLIENT_NAME)
                                                              .logGroupName("/aws/lambda/emfMetricTest")
                                                              .namespace("ExampleSDKV2MetricsEmf")
                                                              .metricLevel(MetricLevel.INFO)
                                                              .metricCategories(MetricCategory.HTTP_CLIENT)
                                                              .build();

        MetricCollector metricCollector = MetricCollector.create("test");
        metricCollector.reportMetric(HttpMetric.HTTP_CLIENT_NAME, "apache-http-client");
        metricCollector.reportMetric(HttpMetric.AVAILABLE_CONCURRENCY, 5);

        MetricCollector childMetricCollector1 = metricCollector.createChild("child1");
        childMetricCollector1.reportMetric(HttpMetric.CONCURRENCY_ACQUIRE_DURATION, java.time.Duration.ofMillis(100));
        MetricCollector childMetricCollector2 = metricCollector.createChild("child2");
        childMetricCollector2.reportMetric(HttpMetric.CONCURRENCY_ACQUIRE_DURATION, java.time.Duration.ofMillis(200));
        publisher.publish(metricCollector.collect());
        assertThat(loggedEvents()).hasSize(4);
    }

    @Test
    void Publish_multipleMetrics() {
        EmfMetricLoggingPublisher publisher = publisherBuilder.logGroupName("/aws/lambda/emfMetricTest").build();
        MetricCollector metricCollector = MetricCollector.create("test");
        metricCollector.reportMetric(HttpMetric.AVAILABLE_CONCURRENCY, 5);
        metricCollector.reportMetric(HttpMetric.CONCURRENCY_ACQUIRE_DURATION, java.time.Duration.ofMillis(100));
        publisher.publish(metricCollector.collect());
        assertThat(loggedEvents()).hasSize(2);
    }

    @Test
    void publish_propertiesFactoryThrowsException_publishesWithoutCustomProperties() {
        EmfMetricLoggingPublisher publisher = publisherBuilder
            .logGroupName("/aws/lambda/emfMetricTest")
            .propertiesFactory(mc -> { throw new RuntimeException("factory failed"); })
            .build();

        MetricCollector metricCollector = MetricCollector.create("test");
        metricCollector.reportMetric(HttpMetric.AVAILABLE_CONCURRENCY, 5);
        publisher.publish(metricCollector.collect());

        // Should have: 1 warning about factory + 1 EMF info log
        boolean hasWarning = loggedEvents().stream()
            .anyMatch(e -> e.getLevel() == Level.WARN
                && e.getMessage().getFormattedMessage().contains("Properties factory threw an exception"));
        assertThat(hasWarning).isTrue();

        boolean hasEmfOutput = loggedEvents().stream()
            .anyMatch(e -> e.getLevel() == Level.INFO
                && e.getMessage().getFormattedMessage().contains("\"_aws\":{"));
        assertThat(hasEmfOutput).isTrue();

        // EMF output should not contain any custom properties
        String emfLog = loggedEvents().stream()
            .filter(e -> e.getLevel() == Level.INFO
                && e.getMessage().getFormattedMessage().contains("\"_aws\":{"))
            .findFirst().get().getMessage().getFormattedMessage();
        assertThat(emfLog).contains("\"AvailableConcurrency\":5");
    }

    @Test
    void publish_propertiesFactoryReturnsNull_publishesWithoutCustomProperties() {
        EmfMetricLoggingPublisher publisher = publisherBuilder
            .logGroupName("/aws/lambda/emfMetricTest")
            .propertiesFactory(mc -> null)
            .build();

        MetricCollector metricCollector = MetricCollector.create("test");
        metricCollector.reportMetric(HttpMetric.AVAILABLE_CONCURRENCY, 5);
        publisher.publish(metricCollector.collect());

        // Should have EMF output without custom properties
        boolean hasEmfOutput = loggedEvents().stream()
            .anyMatch(e -> e.getLevel() == Level.INFO
                && e.getMessage().getFormattedMessage().contains("\"_aws\":{"));
        assertThat(hasEmfOutput).isTrue();

        String emfLog = loggedEvents().stream()
            .filter(e -> e.getLevel() == Level.INFO
                && e.getMessage().getFormattedMessage().contains("\"_aws\":{"))
            .findFirst().get().getMessage().getFormattedMessage();
        assertThat(emfLog).contains("\"AvailableConcurrency\":5");
        // No warning should be logged for null return
        boolean hasWarning = loggedEvents().stream()
            .anyMatch(e -> e.getLevel() == Level.WARN);
        assertThat(hasWarning).isFalse();
    }

    @Test
    void publish_statefulFactory_eachPublishUsesCurrentMap() {
        AtomicInteger counter = new AtomicInteger(0);
        EmfMetricLoggingPublisher publisher = publisherBuilder
            .logGroupName("/aws/lambda/emfMetricTest")
            .propertiesFactory(mc -> {
                int count = counter.incrementAndGet();
                Map<String, String> map = new HashMap<String, String>();
                map.put("InvocationCount", String.valueOf(count));
                return map;
            })
            .build();

        // First publish
        MetricCollector mc1 = MetricCollector.create("test1");
        mc1.reportMetric(HttpMetric.AVAILABLE_CONCURRENCY, 5);
        publisher.publish(mc1.collect());

        // Second publish
        MetricCollector mc2 = MetricCollector.create("test2");
        mc2.reportMetric(HttpMetric.AVAILABLE_CONCURRENCY, 10);
        publisher.publish(mc2.collect());

        // Collect all EMF info logs
        List<String> emfLogs = loggedEvents().stream()
            .filter(e -> e.getLevel() == Level.INFO
                && e.getMessage().getFormattedMessage().contains("\"_aws\":{"))
            .map(e -> e.getMessage().getFormattedMessage())
            .collect(java.util.stream.Collectors.toList());

        assertThat(emfLogs).hasSize(2);
        assertThat(emfLogs.get(0)).contains("\"InvocationCount\":\"1\"");
        assertThat(emfLogs.get(1)).contains("\"InvocationCount\":\"2\"");
    }
}
