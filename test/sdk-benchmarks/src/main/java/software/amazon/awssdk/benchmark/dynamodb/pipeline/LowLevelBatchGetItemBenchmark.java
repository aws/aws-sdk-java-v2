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

package software.amazon.awssdk.benchmark.dynamodb.pipeline;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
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
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import software.amazon.awssdk.benchmark.dynamodb.DynamoDbBenchmarkConstant;
import software.amazon.awssdk.benchmark.dynamodb.fixture.DynamoDbBenchmarkFixture;
import software.amazon.awssdk.benchmark.dynamodb.mock.DynamoDbMockClientFactory;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.BatchGetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.BatchGetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.KeysAndAttributes;

/**
 * Sync BatchGetItem through the full client-side pipeline, against a mock HTTP client that returns a response with
 * nested list and map members.
 *
 * <p>{@link #batchGetItem()} times the whole pipeline: endpoint resolution → marshalling → SigV4 → HTTP construction →
 * mock HTTP → unmarshalling → attaching response metadata and the HTTP response with {@code toBuilder()}.
 * {@link #responseToBuilder()} times only the last step, {@code toBuilder().sdkHttpResponse(...).build()}, on a
 * prebuilt response. Setup (client, fixture, request) is outside the timed methods.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5)
@Measurement(iterations = 5)
@Fork(2)
public class LowLevelBatchGetItemBenchmark {

    private static final int ITEM_COUNT = 25;

    private DynamoDbClient client;
    private BatchGetItemRequest request;
    private BatchGetItemResponse response;
    private SdkHttpResponse httpResponse;

    @Setup(Level.Trial)
    public void setup() {
        DynamoDbBenchmarkFixture fixture = DynamoDbBenchmarkFixture.create();
        List<Map<String, AttributeValue>> items = new ArrayList<>(ITEM_COUNT);
        List<Map<String, AttributeValue>> keys = new ArrayList<>(ITEM_COUNT);
        for (int i = 0; i < ITEM_COUNT; i++) {
            AttributeValue partitionKey = AttributeValue.fromS("benchmark-item-" + i);
            Map<String, AttributeValue> item = new LinkedHashMap<>(fixture.attributeMap());
            item.put(DynamoDbBenchmarkFixture.PARTITION_KEY_NAME, partitionKey);
            items.add(item);
            keys.add(Collections.singletonMap(DynamoDbBenchmarkFixture.PARTITION_KEY_NAME, partitionKey));
        }

        client = DynamoDbMockClientFactory.syncBatchGetItemClient(DynamoDbBenchmarkConstant.TABLE_NAME, items);
        request = BatchGetItemRequest.builder()
                                     .requestItems(Collections.singletonMap(
                                         DynamoDbBenchmarkConstant.TABLE_NAME,
                                         KeysAndAttributes.builder().keys(keys).build()))
                                     .build();

        // One-time smoke call: verifies the mock BatchGetItem body unmarshals to every item, and
        // intentionally warms/initializes the SDK pipeline before JMH warmup iterations begin.
        response = client.batchGetItem(request);
        List<Map<String, AttributeValue>> returned = response.responses().get(DynamoDbBenchmarkConstant.TABLE_NAME);
        if (returned == null || returned.size() != ITEM_COUNT) {
            throw new IllegalStateException("BatchGetItem smoke call did not deserialize " + ITEM_COUNT + " items");
        }
        httpResponse = response.sdkHttpResponse();
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        if (client != null) {
            client.close();
        }
    }

    @Benchmark
    public BatchGetItemResponse batchGetItem() {
        return client.batchGetItem(request);
    }

    @Benchmark
    public BatchGetItemResponse responseToBuilder() {
        return (BatchGetItemResponse) response.toBuilder().sdkHttpResponse(httpResponse).build();
    }
}
