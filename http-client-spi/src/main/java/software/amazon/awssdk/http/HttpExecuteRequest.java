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

package software.amazon.awssdk.http;

import java.util.Optional;
import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.metrics.MetricCollector;
import software.amazon.awssdk.utils.Validate;

/**
 * Request object containing the parameters necessary to make a synchronous HTTP request.
 *
 * @see SdkHttpClient
 */
@SdkPublicApi
public final class HttpExecuteRequest {

    private final SdkHttpRequest request;
    private final Optional<ContentStreamProvider> contentStreamProvider;
    private final MetricCollector metricCollector;
    private final SdkHttpExecutionAttributes sdkHttpExecutionAttributes;

    private HttpExecuteRequest(BuilderImpl builder) {
        this.request = builder.request;
        this.contentStreamProvider = builder.contentStreamProvider;
        this.metricCollector = builder.metricCollector;
        this.sdkHttpExecutionAttributes = builder.executionAttributesBuilder.build();
    }

    /**
     * @return The HTTP request.
     */
    public SdkHttpRequest httpRequest() {
        return request;
    }

    /**
     * @return The {@link ContentStreamProvider}.
     */
    public Optional<ContentStreamProvider> contentStreamProvider() {
        return contentStreamProvider;
    }

    /**
     * @return The {@link MetricCollector}.
     */
    public Optional<MetricCollector> metricCollector() {
        return Optional.ofNullable(metricCollector);
    }

    /**
     * Returns the HTTP execution attributes associated with this request.
     *
     * @return The HTTP execution attributes.
     */
    public SdkHttpExecutionAttributes httpExecutionAttributes() {
        return sdkHttpExecutionAttributes;
    }

    public static Builder builder() {
        return new BuilderImpl();
    }

    public interface Builder {
        /**
         * Set the HTTP request to be executed by the client.
         *
         * @param request The request.
         * @return This builder for method chaining.
         */
        Builder request(SdkHttpRequest request);

        /**
         * Set the {@link ContentStreamProvider} to be executed by the client.
         * @param contentStreamProvider The content stream provider
         * @return This builder for method chaining
         */
        Builder contentStreamProvider(ContentStreamProvider contentStreamProvider);

        /**
         * Set the {@link MetricCollector} to be used by the HTTP client to
         * report metrics collected for this request.
         *
         * @param metricCollector The metric collector.
         * @return This builder for method chaining.
         */
        Builder metricCollector(MetricCollector metricCollector);

        /**
         * Adds an HTTP execution attribute to this request.
         *
         * @param attribute The execution attribute.
         * @param value The value of the execution attribute.
         * @param <T> The type of the execution attribute.
         * @return This builder for method chaining.
         */
        <T> Builder putHttpExecutionAttribute(SdkHttpExecutionAttribute<T> attribute, T value);

        /**
         * Sets the HTTP execution attributes for this request.
         *
         * <p>This replaces attributes configured through
         * {@link #putHttpExecutionAttribute(SdkHttpExecutionAttribute, Object)}.
         *
         * @param executionAttributes The execution attributes.
         * @return This builder for method chaining.
         * @throws NullPointerException If {@code executionAttributes} is null.
         */
        Builder httpExecutionAttributes(SdkHttpExecutionAttributes executionAttributes);

        HttpExecuteRequest build();
    }

    private static class BuilderImpl implements Builder {
        private SdkHttpRequest request;
        private Optional<ContentStreamProvider> contentStreamProvider = Optional.empty();
        private MetricCollector metricCollector;
        private SdkHttpExecutionAttributes.Builder executionAttributesBuilder = SdkHttpExecutionAttributes.builder();

        @Override
        public Builder request(SdkHttpRequest request) {
            this.request = request;
            return this;
        }

        @Override
        public Builder contentStreamProvider(ContentStreamProvider contentStreamProvider) {
            this.contentStreamProvider = Optional.ofNullable(contentStreamProvider);
            return this;
        }

        @Override
        public Builder metricCollector(MetricCollector metricCollector) {
            this.metricCollector = metricCollector;
            return this;
        }

        @Override
        public <T> Builder putHttpExecutionAttribute(SdkHttpExecutionAttribute<T> attribute, T value) {
            this.executionAttributesBuilder.put(attribute, value);
            return this;
        }

        @Override
        public Builder httpExecutionAttributes(SdkHttpExecutionAttributes executionAttributes) {
            Validate.paramNotNull(executionAttributes, "executionAttributes");
            this.executionAttributesBuilder = executionAttributes.toBuilder();
            return this;
        }

        @Override
        public HttpExecuteRequest build() {
            return new HttpExecuteRequest(this);
        }
    }
}
