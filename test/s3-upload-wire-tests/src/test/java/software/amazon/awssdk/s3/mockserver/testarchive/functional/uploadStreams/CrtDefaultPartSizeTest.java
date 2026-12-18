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

package software.amazon.awssdk.s3.mockserver.testarchive.functional.uploadStreams;

import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuVerifiers;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.services.s3.S3AsyncClient;

public class CrtDefaultPartSizeTest extends S3TestBase {

    private static final String KEY = "crt-default-part-size";

    private static final int SIZE = 50 * 1024 * 1024;

    private static final int CRT_DEFAULT_PART_SIZE = 8 * 1024 * 1024;

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("software.amazon.awssdk.s3.mockserver.testarchive.Sweeps#crtCreate")
    void putObject_defaultCrtClient_uploadsEightMiBParts(ClientConfig config) throws Exception {
        S3AsyncClient s3 = asyncClient(config);
        Payload payload = Payload.ofSize(SIZE);
        PutMpuMockResponders.registerMultipartUpload(mockServer());

        FutureWait.await(s3.putObject(r -> r.bucket(bucket()).key(KEY),
                AsyncRequestBody.fromBytes(payload.toByteArray())));

        PutMpuVerifiers.awaitQuiescence(mockServer());
        List<software.amazon.awssdk.s3.mockserver.server.CapturedRequest> parts =
                PutMpuVerifiers.latestAttemptPerPart(mockServer());
        PutMpuVerifiers.assertPartsAtSize(payload, parts, CRT_DEFAULT_PART_SIZE);
        PutMpuVerifiers.assertMultipartUpload(mockServer(), payload);
    }
}
