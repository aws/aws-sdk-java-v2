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

package software.amazon.awssdk.benchmark.httpclient;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.apache5.internal.Apache5HttpRequestConfig;
import software.amazon.awssdk.http.apache5.internal.impl.Apache5HttpRequestFactory;

/**
 * Measures the per-call cost of {@link Apache5HttpRequestFactory#create}, which converts the SDK's request into an
 * Apache 5 request and copies its headers.
 *
 * <p>The request is a signed DynamoDB {@code GetItem}: a {@code POST} with a small JSON body and the headers the SDK sends
 * for it, including {@code Host} and {@code Content-Length}, which the factory does not copy. Run with {@code -prof gc}
 * for bytes allocated per operation.
 */
@State(Scope.Thread)
@Warmup(iterations = 5, time = 2, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 3, timeUnit = TimeUnit.SECONDS)
@Fork(3)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class Apache5HttpRequestFactoryBenchmark {
    private static final String BODY = "{\"TableName\":\"table\",\"Key\":{\"id\":{\"S\":\"key\"}}}";

    private Apache5HttpRequestFactory factory;
    private Apache5HttpRequestConfig requestConfig;
    private HttpExecuteRequest request;

    @Setup(Level.Trial)
    public void setup() {
        factory = new Apache5HttpRequestFactory();
        requestConfig = Apache5HttpRequestConfig.builder()
                                                .connectionAcquireTimeout(Duration.ofSeconds(10))
                                                .socketTimeout(Duration.ofSeconds(30))
                                                .build();
        SdkHttpRequest httpRequest =
            SdkHttpRequest.builder()
                          .method(SdkHttpMethod.POST)
                          .protocol("https")
                          .host("dynamodb.us-west-2.amazonaws.com")
                          .encodedPath("/")
                          .putHeader("Host", "dynamodb.us-west-2.amazonaws.com")
                          .putHeader("amz-sdk-invocation-id", "5e0c5f1a-9d8e-4b0f-8f4e-3c2b1a0d9e8f")
                          .putHeader("amz-sdk-request", "attempt=1; max=3")
                          .putHeader("Authorization",
                                     "AWS4-HMAC-SHA256 Credential=akid/20260101/us-west-2/dynamodb/aws4_request, "
                                     + "SignedHeaders=amz-sdk-invocation-id;amz-sdk-request;content-length;"
                                     + "content-type;host;x-amz-date;x-amz-target, "
                                     + "Signature=0000000000000000000000000000000000000000000000000000000000000000")
                          .putHeader("Content-Length", Integer.toString(BODY.length()))
                          .putHeader("Content-Type", "application/x-amz-json-1.0")
                          .putHeader("User-Agent", "aws-sdk-java/2.0 ua/2.1 os/Linux lang/java/25 md/io#sync "
                                                   + "md/http#Apache5 m/D,N")
                          .putHeader("X-Amz-Date", "20260101T000000Z")
                          .putHeader("X-Amz-Target", "DynamoDB_20120810.GetItem")
                          .build();
        request = HttpExecuteRequest.builder()
                                    .request(httpRequest)
                                    .contentStreamProvider(ContentStreamProvider.fromUtf8String(BODY))
                                    .build();
    }

    @Benchmark
    public HttpUriRequestBase create() {
        return factory.create(request, requestConfig);
    }

    public static void main(String... args) throws Exception {
        Options opt = new OptionsBuilder()
            .include(Apache5HttpRequestFactoryBenchmark.class.getSimpleName())
            .addProfiler("gc")
            .build();
        new Runner(opt).run();
    }
}
