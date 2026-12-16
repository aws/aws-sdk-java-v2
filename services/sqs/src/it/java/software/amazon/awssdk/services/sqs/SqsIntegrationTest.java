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

package software.amazon.awssdk.services.sqs;

import static org.junit.Assert.assertEquals;

import java.time.Clock;
import java.time.Duration;
import org.junit.Test;
import software.amazon.awssdk.core.SdkGlobalTime;
import software.amazon.awssdk.core.internal.SdkInternalTestAdvancedClientOption;
import software.amazon.awssdk.services.sqs.model.ListQueuesRequest;

/**
 * Integration tests for the SQS Java client.
 */
public class SqsIntegrationTest extends IntegrationTestBase {

    @Test
    @SuppressWarnings("deprecation")
    public void clockSkewFailure_correctsClientTimeOffset() throws Exception {
        int globalTimeOffset = SdkGlobalTime.getGlobalTimeOffset();
        Clock skewedClock = Clock.offset(Clock.systemUTC(), Duration.ofHours(1));
        try (SqsAsyncClient sqsClient = SqsAsyncClient.builder()
                                                      .credentialsProvider(getCredentialsProvider())
                                                      .overrideConfiguration(c -> c.putAdvancedOption(
                                                          SdkInternalTestAdvancedClientOption.CLIENT_CLOCK,
                                                          skewedClock))
                                                      .build()) {
            sqsClient.listQueues(ListQueuesRequest.builder().build())
                     .thenCompose(ignored -> {
                         assertEquals(globalTimeOffset, SdkGlobalTime.getGlobalTimeOffset());
                         return sqsClient.listQueues(ListQueuesRequest.builder().build());
                     })
                     .thenRun(() -> assertEquals(globalTimeOffset, SdkGlobalTime.getGlobalTimeOffset()))
                     .join();
        }
    }
}
