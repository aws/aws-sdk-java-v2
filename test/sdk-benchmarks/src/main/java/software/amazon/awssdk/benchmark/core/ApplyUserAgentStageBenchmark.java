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

package software.amazon.awssdk.benchmark.core;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.SelectedAuthScheme;
import software.amazon.awssdk.core.client.config.SdkAdvancedClientOption;
import software.amazon.awssdk.core.client.config.SdkClientConfiguration;
import software.amazon.awssdk.core.client.config.SdkClientOption;
import software.amazon.awssdk.core.http.ExecutionContext;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.core.internal.http.HttpClientDependencies;
import software.amazon.awssdk.core.internal.http.RequestExecutionContext;
import software.amazon.awssdk.core.internal.http.pipeline.stages.ApplyUserAgentStage;
import software.amazon.awssdk.core.internal.useragent.SdkClientUserAgentProperties;
import software.amazon.awssdk.core.internal.useragent.SdkUserAgentBuilder;
import software.amazon.awssdk.core.internal.useragent.UserAgentConstant;
import software.amazon.awssdk.core.useragent.AdditionalMetadata;
import software.amazon.awssdk.core.useragent.BusinessMetricCollection;
import software.amazon.awssdk.core.useragent.BusinessMetricFeatureId;
import software.amazon.awssdk.core.util.SystemUserAgent;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner;
import software.amazon.awssdk.http.auth.spi.scheme.AuthSchemeOption;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;

/**
 * Measures the per-call cost of {@link ApplyUserAgentStage}, the request pipeline stage that builds the
 * {@code User-Agent} header.
 *
 * <p>Each operation copies the client's {@link HttpClientDependencies} with the call's configuration, builds the stage
 * from the copy, and runs it. The dependencies are built with one configuration instance and every call passes a
 * second, fixed instance. Each call gets a new business metric collection and, for {@code STREAMING}, a new metadata
 * list. Run with {@code -prof gc} for bytes allocated per operation.
 */
@State(Scope.Thread)
@Warmup(iterations = 5, time = 2, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 3, timeUnit = TimeUnit.SECONDS)
@Fork(3)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class ApplyUserAgentStageBenchmark {

    /**
     * <ul>
     *     <li>{@code DEFAULT}: no user prefix or suffix, no metadata, no api names; the common case.</li>
     *     <li>{@code STREAMING}: request body and response transformer metadata, as a streaming operation adds.</li>
     *     <li>{@code API_NAME}: every request carries the same api name, as the high-level libraries add.</li>
     *     <li>{@code PREFIX_SUFFIX}: the client configures a user agent prefix and suffix.</li>
     *     <li>{@code ALTERNATING}: consecutive calls carry different business metrics.</li>
     *     <li>{@code CYCLE_6}: calls cycle through 6 business metric sets, as many as a mixed S3 workload produces.</li>
     *     <li>{@code UNIQUE}: every call carries business metrics no earlier call carried.</li>
     * </ul>
     */
    @Param({"DEFAULT", "STREAMING", "API_NAME", "PREFIX_SUFFIX", "ALTERNATING", "CYCLE_6", "UNIQUE"})
    public String scenario;

    private HttpClientDependencies clientDependencies;
    private SdkClientConfiguration clientConfiguration;
    private RequestExecutionContext context;
    private ExecutionAttributes executionAttributes;
    private SdkHttpFullRequest.Builder request;
    private boolean streaming;
    private boolean alternating;
    private boolean cycle6;
    private boolean unique;
    private long calls;

    @Setup(Level.Trial)
    public void setup() {
        SdkClientConfiguration.Builder config =
            SdkClientConfiguration.builder()
                                  .option(SdkClientOption.CLIENT_USER_AGENT, clientUserAgent());
        if ("PREFIX_SUFFIX".equals(scenario)) {
            config.option(SdkAdvancedClientOption.USER_AGENT_PREFIX, " my-prefix/1.0 ")
                  .option(SdkAdvancedClientOption.USER_AGENT_SUFFIX, " my-suffix/2.0 ");
        }
        SdkClientConfiguration handlerConfiguration = config.build();
        clientDependencies = HttpClientDependencies.builder().clientConfiguration(handlerConfiguration).build();
        clientConfiguration = handlerConfiguration.toBuilder()
                                                  .option(SdkClientOption.API_METADATA, "DynamoDB#2.0")
                                                  .build();

        streaming = "STREAMING".equals(scenario);
        alternating = "ALTERNATING".equals(scenario);
        cycle6 = "CYCLE_6".equals(scenario);
        unique = "UNIQUE".equals(scenario);

        GetItemRequest.Builder originalRequest = GetItemRequest.builder().tableName("table");
        if ("API_NAME".equals(scenario)) {
            originalRequest.overrideConfiguration(o -> o.addApiName(a -> a.name("hll").version("ddb-enh")));
        }

        AwsCredentialsIdentity identity =
            StaticCredentialsProvider.create(AwsBasicCredentials.create("akid", "skid")).resolveCredentials();
        SelectedAuthScheme<AwsCredentialsIdentity> selectedAuthScheme =
            new SelectedAuthScheme<>(CompletableFuture.completedFuture(identity),
                                     AwsV4HttpSigner.create(),
                                     AuthSchemeOption.builder().schemeId("aws.auth#sigv4").build());

        executionAttributes = new ExecutionAttributes();
        executionAttributes.putAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME, selectedAuthScheme);
        ExecutionContext executionContext = ExecutionContext.builder().executionAttributes(executionAttributes).build();
        context = RequestExecutionContext.builder()
                                         .originalRequest(originalRequest.build())
                                         .executionContext(executionContext)
                                         .build();

        request = SdkHttpFullRequest.builder()
                                    .method(SdkHttpMethod.POST)
                                    .protocol("https")
                                    .host("dynamodb.us-west-2.amazonaws.com")
                                    .putHeader("Content-Type", "application/x-amz-json-1.0")
                                    .putHeader("X-Amz-Target", "DynamoDB_20120810.GetItem");
    }

    @Benchmark
    public SdkHttpFullRequest.Builder applyUserAgent() throws Exception {
        executionAttributes.putAttribute(SdkInternalExecutionAttribute.BUSINESS_METRICS, businessMetrics());
        if (streaming) {
            executionAttributes.putAttribute(SdkInternalExecutionAttribute.USER_AGENT_METADATA, streamingMetadata());
        }
        HttpClientDependencies callDependencies =
            clientDependencies.toBuilder().clientConfiguration(clientConfiguration).build();
        return new ApplyUserAgentStage(callDependencies).execute(request, context);
    }

    /**
     * The per-call setup of {@link #applyUserAgent()} without the stage, so that the stage's own cost is the difference.
     */
    @Benchmark
    public HttpClientDependencies setupOnly() {
        executionAttributes.putAttribute(SdkInternalExecutionAttribute.BUSINESS_METRICS, businessMetrics());
        if (streaming) {
            executionAttributes.putAttribute(SdkInternalExecutionAttribute.USER_AGENT_METADATA, streamingMetadata());
        }
        return clientDependencies.toBuilder().clientConfiguration(clientConfiguration).build();
    }

    private BusinessMetricCollection businessMetrics() {
        BusinessMetricCollection metrics = new BusinessMetricCollection();
        metrics.addMetric(BusinessMetricFeatureId.RETRY_MODE_STANDARD.value());
        metrics.addMetric(BusinessMetricFeatureId.HTTP_CLIENT_EXPLICIT_INSTANCE.value());
        metrics.addMetric(BusinessMetricFeatureId.ACCOUNT_ID_MODE_PREFERRED.value());
        if (!alternating || (calls++ & 1) == 0) {
            metrics.addMetric(BusinessMetricFeatureId.ENDPOINT_OVERRIDE.value());
        }
        if (cycle6) {
            metrics.addMetric(Long.toString(calls++ % 6));
        }
        if (unique) {
            metrics.addMetric(Long.toString(calls++, Character.MAX_RADIX));
        }
        return metrics;
    }

    private static List<AdditionalMetadata> streamingMetadata() {
        List<AdditionalMetadata> metadata = new ArrayList<>();
        metadata.add(AdditionalMetadata.builder().name("rb").value("f").build());
        metadata.add(AdditionalMetadata.builder().name("rt").value("b").build());
        return metadata;
    }

    private static String clientUserAgent() {
        SdkClientUserAgentProperties properties = new SdkClientUserAgentProperties();
        properties.putProperty(UserAgentConstant.RETRY_MODE, "standard");
        properties.putProperty(UserAgentConstant.IO, "sync");
        properties.putProperty(UserAgentConstant.HTTP, "Apache5");
        return SdkUserAgentBuilder.buildClientUserAgentString(SystemUserAgent.getOrCreate(), properties);
    }

    public static void main(String... args) throws Exception {
        Options opt = new OptionsBuilder()
            .include(ApplyUserAgentStageBenchmark.class.getSimpleName())
            .addProfiler("gc")
            .build();
        new Runner(opt).run();
    }
}
