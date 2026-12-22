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

import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.s3.mockserver.testarchive.Dimension;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Response;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;

enum UploadCall {
    PUT_OBJECT("putObject"),
    UPLOAD_PART("uploadPart");

    private static final String UPLOAD_ID = "mockserver-fake-upload-id";

    private static final String EXPECTED_BUCKET_OWNER = "111122223333";

    private final String label;

    UploadCall(String label) {
        this.label = label;
    }

    static Dimension<UploadCall> both() {
        return Dimension.of("call", c -> c.label, Arrays.asList(values()));
    }

    S3Response send(S3Client s3, String bucket, String key, RequestBody body) {
        switch (this) {
            case UPLOAD_PART:
                return s3.uploadPart(uploadPartRequest(bucket, key), body);
            case PUT_OBJECT:
            default:
                return s3.putObject(putObjectRequest(bucket, key), body);
        }
    }

    CompletableFuture<? extends S3Response> send(S3AsyncClient s3, String bucket, String key, AsyncRequestBody body) {
        switch (this) {
            case UPLOAD_PART:
                return s3.uploadPart(uploadPartRequest(bucket, key), body);
            case PUT_OBJECT:
            default:
                return s3.putObject(putObjectRequest(bucket, key), body);
        }
    }

    private static PutObjectRequest putObjectRequest(String bucket, String key) {
        return PutObjectRequest.builder().bucket(bucket).key(key).expectedBucketOwner(EXPECTED_BUCKET_OWNER).build();
    }

    private static UploadPartRequest uploadPartRequest(String bucket, String key) {
        return UploadPartRequest.builder().bucket(bucket).key(key).uploadId(UPLOAD_ID).partNumber(1)
                .expectedBucketOwner(EXPECTED_BUCKET_OWNER).build();
    }
}
