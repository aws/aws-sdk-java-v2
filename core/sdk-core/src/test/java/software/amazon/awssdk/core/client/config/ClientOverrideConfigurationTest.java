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

package software.amazon.awssdk.core.client.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.interceptor.ExecutionAttribute;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.core.internal.http.request.SlowExecutionInterceptor;
import software.amazon.awssdk.metrics.MetricPublisher;
import software.amazon.awssdk.utils.ImmutableMap;

public class ClientOverrideConfigurationTest {
    private static final ConcurrentMap<String, ExecutionAttribute<Object>> ATTR_POOL = new ConcurrentHashMap<>();

    private static ExecutionAttribute<Object> attr(String name) {
        name = ClientOverrideConfigurationTest.class.getName() + ":" + name;
        return ATTR_POOL.computeIfAbsent(name, ExecutionAttribute::new);
    }

    @Test
    public void addingSameItemTwice_shouldOverride() {
        ClientOverrideConfiguration configuration = ClientOverrideConfiguration.builder()
                .putHeader("value", "foo")
                .putHeader("value", "bar")
                .putAdvancedOption(SdkAdvancedClientOption
                        .USER_AGENT_SUFFIX, "foo")
                .putAdvancedOption(SdkAdvancedClientOption
                        .USER_AGENT_SUFFIX, "bar")
                .build();

        assertThat(configuration.headers().get("value")).containsExactly("bar");
        assertThat(configuration.advancedOption(SdkAdvancedClientOption.USER_AGENT_SUFFIX).get()).isEqualTo("bar");

        ClientOverrideConfiguration anotherConfig = configuration.toBuilder().putHeader("value", "foobar").build();
        assertThat(anotherConfig.headers().get("value")).containsExactly("foobar");
    }

    @Test
    void clockSkewCorrectionEnabled_whenUnset_returnsEmpty() {
        ClientOverrideConfiguration configuration = ClientOverrideConfiguration.builder().build();

        assertThat(configuration.clockSkewCorrectionEnabled()).isEmpty();
        assertThat(configuration.toBuilder().clockSkewCorrectionEnabled()).isNull();
    }

    @Test
    void clockSkewCorrectionEnabled_whenSet_preservesValueAcrossCopy() {
        ClientOverrideConfiguration configuration =
            ClientOverrideConfiguration.builder()
                                       .clockSkewCorrectionEnabled(false)
                                       .build();

        assertThat(configuration.clockSkewCorrectionEnabled()).contains(false);
        assertThat(configuration.toBuilder().clockSkewCorrectionEnabled()).isFalse();
        assertThat(configuration.asSdkClientConfiguration()
                                .option(SdkClientOption.CONFIGURED_CLOCK_SKEW_CORRECTION_ENABLED)).isFalse();
        assertThat(configuration.asSdkClientConfiguration()
                                .option(SdkClientOption.CLOCK_SKEW_CORRECTION_ENABLED)).isNull();
    }

    @Test
    void clockSkewCorrectionEnabled_whenOnlyResolvedValueExists_doesNotCopyAsConfigured() {
        SdkClientConfiguration resolvedConfiguration =
            SdkClientConfiguration.builder()
                                  .option(SdkClientOption.CLOCK_SKEW_CORRECTION_ENABLED, false)
                                  .build();

        ClientOverrideConfiguration copy = resolvedConfiguration.asOverrideConfiguration().toBuilder().build();

        assertThat(copy.clockSkewCorrectionEnabled()).contains(false);
        assertThat(copy.asSdkClientConfiguration()
                       .option(SdkClientOption.CONFIGURED_CLOCK_SKEW_CORRECTION_ENABLED)).isNull();
        assertThat(copy.asSdkClientConfiguration()
                       .option(SdkClientOption.CLOCK_SKEW_CORRECTION_ENABLED)).isNull();
    }

    @Test
    void clockSkewCorrectionEnabled_whenSetAfterResolvedValue_usesConfiguredValue() {
        SdkClientConfiguration resolvedConfiguration =
            SdkClientConfiguration.builder()
                                  .option(SdkClientOption.CLOCK_SKEW_CORRECTION_ENABLED, false)
                                  .build();

        ClientOverrideConfiguration copy =
            resolvedConfiguration.asOverrideConfiguration()
                                 .toBuilder()
                                 .clockSkewCorrectionEnabled(true)
                                 .build();

        assertThat(copy.clockSkewCorrectionEnabled()).contains(true);
        assertThat(copy.asSdkClientConfiguration()
                       .option(SdkClientOption.CONFIGURED_CLOCK_SKEW_CORRECTION_ENABLED)).isTrue();
        assertThat(copy.asSdkClientConfiguration()
                       .option(SdkClientOption.CLOCK_SKEW_CORRECTION_ENABLED)).isNull();
    }

    @Test
    void setClockSkewCorrectionEnabled_setsValue() {
        ClientOverrideConfiguration.DefaultBuilder builder =
            (ClientOverrideConfiguration.DefaultBuilder) ClientOverrideConfiguration.builder();

        builder.setClockSkewCorrectionEnabled(false);

        assertThat(builder.clockSkewCorrectionEnabled()).isFalse();
    }

    @Test
    public void settingCollection_shouldOverrideAddItem() {
        ClientOverrideConfiguration configuration = ClientOverrideConfiguration.builder()
                .putHeader("value", "foo")
                .headers(ImmutableMap.of("value",
                        Arrays.asList
                                ("hello",
                                        "world")))
                .putAdvancedOption(SdkAdvancedClientOption
                        .USER_AGENT_SUFFIX, "test")
                .advancedOptions(new HashMap<>())
                .putAdvancedOption(SdkAdvancedClientOption
                        .USER_AGENT_PREFIX, "test")
                .addExecutionInterceptor(new SlowExecutionInterceptor())
                .executionInterceptors(new ArrayList<>())
                .build();

        assertThat(configuration.headers().get("value")).containsExactly("hello", "world");
        assertFalse(configuration.advancedOption(SdkAdvancedClientOption.USER_AGENT_SUFFIX).isPresent());
        assertThat(configuration.advancedOption(SdkAdvancedClientOption.USER_AGENT_PREFIX).get()).isEqualTo("test");
        assertTrue(configuration.executionInterceptors().isEmpty());
    }

    @Test
    public void addSameItemAfterSetCollection_shouldOverride() {
        ImmutableMap<String, List<String>> map =
                ImmutableMap.of("value", Arrays.asList("hello", "world"));
        ClientOverrideConfiguration configuration = ClientOverrideConfiguration.builder()
                .headers(map)
                .putHeader("value", "blah")
                .build();

        assertThat(configuration.headers().get("value")).containsExactly("blah");
    }

    @Test
    public void shouldGuaranteeImmutability() {
        List<String> headerValues = new ArrayList<>();
        headerValues.add("bar");
        Map<String, List<String>> headers = new HashMap<>();
        headers.put("foo", headerValues);

        List<ExecutionInterceptor> executionInterceptors = new ArrayList<>();
        SlowExecutionInterceptor slowExecutionInterceptor = new SlowExecutionInterceptor();
        executionInterceptors.add(slowExecutionInterceptor);

        ClientOverrideConfiguration.Builder configurationBuilder =
                ClientOverrideConfiguration.builder().executionInterceptors(executionInterceptors)
                        .headers(headers);

        headerValues.add("test");
        headers.put("new header", Collections.singletonList("new value"));
        executionInterceptors.clear();

        assertThat(configurationBuilder.headers().size()).isEqualTo(1);
        assertThat(configurationBuilder.headers().get("foo")).containsExactly("bar");
        assertThat(configurationBuilder.executionInterceptors()).containsExactly(slowExecutionInterceptor);
    }

    @Test
    public void metricPublishers_createsCopy() {
        List<MetricPublisher> publishers = new ArrayList<>();
        publishers.add(mock(MetricPublisher.class));
        List<MetricPublisher> toModify = new ArrayList<>(publishers);

        ClientOverrideConfiguration overrideConfig = ClientOverrideConfiguration.builder()
                .metricPublishers(toModify)
                .build();

        toModify.clear();

        assertThat(overrideConfig.metricPublishers()).isEqualTo(publishers);
    }

    @Test
    public void addMetricPublisher_maintainsAllAdded() {
        List<MetricPublisher> publishers = new ArrayList<>();
        publishers.add(mock(MetricPublisher.class));
        publishers.add(mock(MetricPublisher.class));
        publishers.add(mock(MetricPublisher.class));

        ClientOverrideConfiguration.Builder builder = ClientOverrideConfiguration.builder();

        publishers.forEach(builder::addMetricPublisher);

        ClientOverrideConfiguration overrideConfig = builder.build();

        assertThat(overrideConfig.metricPublishers()).isEqualTo(publishers);
    }

    @Test
    public void metricPublishers_overwritesPreviouslyAdded() {
        MetricPublisher firstAdded = mock(MetricPublisher.class);

        List<MetricPublisher> publishers = new ArrayList<>();

        publishers.add(mock(MetricPublisher.class));
        publishers.add(mock(MetricPublisher.class));

        ClientOverrideConfiguration.Builder builder = ClientOverrideConfiguration.builder();

        builder.addMetricPublisher(firstAdded);

        builder.metricPublishers(publishers);

        ClientOverrideConfiguration overrideConfig = builder.build();

        assertThat(overrideConfig.metricPublishers()).isEqualTo(publishers);
    }

    @Test
    public void addMetricPublisher_listPreviouslyAdded_appendedToList() {
        List<MetricPublisher> publishers = new ArrayList<>();

        publishers.add(mock(MetricPublisher.class));
        publishers.add(mock(MetricPublisher.class));

        MetricPublisher thirdAdded = mock(MetricPublisher.class);

        ClientOverrideConfiguration.Builder builder = ClientOverrideConfiguration.builder();

        builder.metricPublishers(publishers);
        builder.addMetricPublisher(thirdAdded);

        ClientOverrideConfiguration overrideConfig = builder.build();

        assertThat(overrideConfig.metricPublishers()).containsExactly(publishers.get(0), publishers.get(1), thirdAdded);
    }

    @Test
    public void executionAttributes_createsCopy() {
        ExecutionAttributes executionAttributes = new ExecutionAttributes();

        ExecutionAttribute testAttribute = attr("TestAttribute");
        String expectedValue = "Value1";
        executionAttributes.putAttribute(testAttribute, expectedValue);

        ClientOverrideConfiguration overrideConfig = ClientOverrideConfiguration.builder()
                .executionAttributes(executionAttributes)
                .build();

        executionAttributes.putAttribute(testAttribute, "Value2");
        assertThat(overrideConfig.executionAttributes().getAttribute(testAttribute)).isEqualTo(expectedValue);
    }

    @Test
    public void executionAttributes_isImmutable() {
        ExecutionAttributes executionAttributes = new ExecutionAttributes();

        ExecutionAttribute testAttribute = attr("TestAttribute");
        String expectedValue = "Value1";
        executionAttributes.putAttribute(testAttribute, expectedValue);

        ClientOverrideConfiguration overrideConfig = ClientOverrideConfiguration.builder()
                .executionAttributes(executionAttributes)
                .build();

        try {
            overrideConfig.executionAttributes().putAttribute(testAttribute, 2);
            fail("Expected unsupported operation exception");
        } catch(Exception ex) {
            assertThat(ex instanceof UnsupportedOperationException).isTrue();
        }
    }

    @Test
    public void executionAttributes_maintainsAllAdded() {
        Map<ExecutionAttribute, Object> executionAttributeObjectMap = new HashMap<>();
        for (int i = 0; i < 5; i++) {
            executionAttributeObjectMap.put(attr("Attribute" + i), mock(Object.class));
        }

        ClientOverrideConfiguration.Builder builder = ClientOverrideConfiguration.builder();

        for (Map.Entry<ExecutionAttribute, Object> attributeObjectEntry : executionAttributeObjectMap.entrySet()) {
            builder.putExecutionAttribute(attributeObjectEntry.getKey(), attributeObjectEntry.getValue());
        }

        ClientOverrideConfiguration overrideConfig = builder.build();
        assertThat(overrideConfig.executionAttributes().getAttributes()).isEqualTo(executionAttributeObjectMap);
    }

    @Test
    public void executionAttributes_overwritesPreviouslyAdded() {
        ExecutionAttributes executionAttributes = new ExecutionAttributes();
        for (int i = 0; i < 5; i++) {
            executionAttributes.putAttribute(attr("Attribute" + i), mock(Object.class));
        }

        ClientOverrideConfiguration.Builder builder = ClientOverrideConfiguration.builder();

        builder.putExecutionAttribute(attr("AddedAttribute"), mock(Object.class));
        builder.executionAttributes(executionAttributes);
        ClientOverrideConfiguration overrideConfig = builder.build();
        assertThat(overrideConfig.executionAttributes().getAttributes()).isEqualTo(executionAttributes.getAttributes());
    }

    @Test
    public void executionAttributes_listPreviouslyAdded_appendedToList() {
        ExecutionAttributes executionAttributes = new ExecutionAttributes();
        for (int i = 0; i < 5; i++) {
            executionAttributes.putAttribute(attr("Attribute" + i), mock(Object.class));
        }

        ClientOverrideConfiguration.Builder builder = ClientOverrideConfiguration.builder();

        builder.executionAttributes(executionAttributes);
        ExecutionAttribute addedAttribute = attr("AddedAttribute");
        Object addedValue = mock(Object.class);

        builder.putExecutionAttribute(addedAttribute, addedValue);

        ClientOverrideConfiguration overrideConfig = builder.build();
        assertThat(overrideConfig.executionAttributes().getAttribute(addedAttribute)).isEqualTo(addedValue);
    }

    @Test
    void builder_headersWithEmptyAdditionalHeaders_shouldReturnEmptyMap_shouldNotThrowNullPointerException() {
        ClientOverrideConfiguration.Builder builder = ClientOverrideConfiguration.builder();
        Map<String, List<String>> headers = builder.headers();
        assertDoesNotThrow(() -> headers.isEmpty());
        assertThat(headers).isNotNull();
        Map<String, List<String>> newHeaders = new HashMap<>();
        newHeaders.put("my-key", Collections.singletonList("my-value"));
        assertDoesNotThrow(() -> newHeaders.putAll(headers));
        assertThat(newHeaders).containsEntry("my-key", Collections.singletonList("my-value"))
            .hasSize(1);
    }
}
