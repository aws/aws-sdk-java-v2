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

package software.amazon.awssdk.s3.mockserver.testarchive.functional.downloadStreams;


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.util.List;
import java.util.stream.Stream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.exception.RetryableException;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.feature.builder.ResponseChecksumValidationFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.Apache;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetVerifiers;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.StoredObject;
import software.amazon.awssdk.s3.mockserver.testarchive.ChecksumModeOption;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.StoredObjects;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;

public class GetRetryOnCorruptionTest extends AbstractGetBodyTest<S3Client> {

    private static final Logger LOG = LogManager.getLogger(GetRetryOnCorruptionTest.class);

    private static final int SIZE = 1024 * 1024;

    static Stream<Arguments> retrySweep() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, Apache.class)
                .feature(RetryFeature.class, RetryFeature.Default.class)
                .feature(ResponseChecksumValidationFeature.class, ResponseChecksumValidationFeature.Unset.class)
                .with(StoredObjects.shapes(SIZE, SIZE, StoredObject.Shape.SINGLE_PUT_CRC32))
                .with(ChecksumModeOption.both())
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("retrySweep")
    void getObject_everyAttemptCorrupted_retriedOnlyWhenTransferChecksumFails(ClientConfig config, StoredObject object,
                                                              ChecksumModeOption checksumMode) {
        S3Client s3 = syncClient(config);
        GetObjectRequest request = requestFor(checksumMode, builder -> builder);

        GetMockResponders.register(mockServer(), KEY, object);
        readOrFail(s3, request, (client, req) ->
                client.getObject(req, ResponseTransformer.toBytes()).asByteArray(), "clean pass");
        GetVerifiers.Read cleanRead = singleRead(object);
        GetVerifiers.Integrity integrity = expectedIntegrity(config, checksumMode, object,
                GetVerifiers.Scope.WHOLE_OBJECT, null, 0, SIZE);
        assertThat(cleanRead.scope()).as(() -> "decoded scope of " + cleanRead).isEqualTo(GetVerifiers.Scope.WHOLE_OBJECT);
        assertThat(cleanRead.integrity()).as(() -> "the read the client sent (" + cleanRead + ") can be checked against "
                + cleanRead.integrity() + ", and its configuration [" + config.describe() + "], checksumMode="
                + checksumMode.label() + ", predicts " + integrity).isEqualTo(integrity);
        assertTotalRequests(1);

        assertThat(integrity == GetVerifiers.Integrity.TRANSFER_MD5
                        || integrity == GetVerifiers.Integrity.STORED_CHECKSUM)
                                .as(() -> "this class is about a corruption the SDK detects; " + checksumMode
                        + " left nothing to detect it with (" + integrity + ")").isTrue();
        boolean retryable = integrity == GetVerifiers.Integrity.TRANSFER_MD5;

        mockServer().clearPendingResponses();
        GetMockResponders.registerCorrupting(mockServer(), KEY, object);

        Throwable raised = null;
        try {
            s3.getObject(request, ResponseTransformer.toBytes());
        } catch (Throwable t) {
            raised = t;
        }
        assertThat(raised).as(() -> "a corrupted " + integrity + " read must fail").isNotNull();
        assertIntegrityFailure(raised, integrity, cleanRead);

        if (retryable) {
            assertThat(raised).as("a failed transfer checksum is classified retryable").isInstanceOf(RetryableException.class);
        } else if (raised instanceof RetryableException) {
            fail("a failed stored-checksum comparison must NOT be retryable — retrying cannot fix "
                    + "bytes that do not match what S3 stored, and doing so would re-transfer the "
                    + "whole object for nothing: " + raised);
        }

        List<software.amazon.awssdk.s3.mockserver.server.CapturedRequest> attempts =
                mockServer().requestsMatching(S3RequestFilters.get());
        LOG.info("{} on {}: {} attempt(s), {}", integrity, object.describe(), attempts.size(),
                raised.getClass().getSimpleName());
        int maxAttempts = maxAttemptsOf(s3);
        assertThat(attempts.size()).as(() -> "a corrupted " + integrity + " read should cost "
                        + (retryable ? maxAttempts + " attempts (the client's retry configuration)" : "a single attempt")
                        + ", saw " + attempts.size()).isEqualTo(retryable ? maxAttempts : 1);

        assertTotalRequests(attempts.size());
    }

    private static int maxAttemptsOf(S3Client s3) {
        ClientOverrideConfiguration config = s3.serviceClientConfiguration().overrideConfiguration();
        int maxAttempts = config.retryPolicy().map(policy -> policy.numRetries() + 1)
                .orElseGet(() -> config.retryStrategy().map(strategy -> strategy.maxAttempts())
                        .orElseThrow(() -> new IllegalStateException("the client reports no retry strategy")));
        assertThat(maxAttempts).as(() -> "this class needs retries on; the client allows " + maxAttempts + " attempt(s)")
                .isGreaterThan(1);
        return maxAttempts;
    }
}
