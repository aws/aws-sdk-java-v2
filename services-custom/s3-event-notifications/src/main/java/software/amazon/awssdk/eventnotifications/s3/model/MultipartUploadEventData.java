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

package software.amazon.awssdk.eventnotifications.s3.model;

import java.util.Objects;
import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.utils.ToString;

/**
 * The MultipartUploadEventData is only visible for the following events:
 * <ul>
 *     <li>{@code s3:MultipartUpload:PartUploaded}, fired on the
 *     <a href="https://docs.aws.amazon.com/AmazonS3/latest/API/API_UploadPart.html">UploadPart</a> API call</li>
 *     <li>{@code s3:MultipartUpload:PartCopied}, fired on the
 *     <a href="https://docs.aws.amazon.com/AmazonS3/latest/API/API_UploadPartCopy.html">UploadPartCopy</a>
 *     API call</li>
 *     <li>{@code s3:MultipartUpload:Aborted}, fired on the
 *     <a href="https://docs.aws.amazon.com/AmazonS3/latest/API/API_AbortMultipartUpload.html">AbortMultipartUpload</a>
 *     API call</li>
 *     <li>{@code s3:ObjectCreated:CompleteMultipartUpload}, fired on the
 *     <a href="https://docs.aws.amazon.com/AmazonS3/latest/API/API_CompleteMultipartUpload.html">
 *     CompleteMultipartUpload</a> API call</li>
 * </ul>
 * The {@code uploadId} is always present. The {@code partNumber}, {@code partSize} and {@code partETag} fields are only
 * present for {@code PartUploaded} and {@code PartCopied} events.
 */
@SdkPublicApi
public class MultipartUploadEventData {

    private final String uploadId;
    private final Integer partNumber;
    private final Long partSize;
    private final String partETag;

    public MultipartUploadEventData(String uploadId, Integer partNumber, Long partSize, String partETag) {
        this.uploadId = uploadId;
        this.partNumber = partNumber;
        this.partSize = partSize;
        this.partETag = partETag;
    }

    /**
     * @return the ID of the multipart upload.
     */
    public String getUploadId() {
        return uploadId;
    }

    /**
     * @return the part number. Only present for {@code PartUploaded} and {@code PartCopied} events.
     */
    public Integer getPartNumber() {
        return partNumber;
    }

    /**
     * @return the size of the part in bytes. Only present for {@code PartUploaded} and {@code PartCopied} events.
     */
    public Long getPartSize() {
        return partSize;
    }

    /**
     * @return the ETag of the part. Only present for {@code PartUploaded} and {@code PartCopied} events.
     */
    public String getPartETag() {
        return partETag;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }

        MultipartUploadEventData that = (MultipartUploadEventData) o;

        if (!Objects.equals(uploadId, that.uploadId)) {
            return false;
        }
        if (!Objects.equals(partNumber, that.partNumber)) {
            return false;
        }
        if (!Objects.equals(partSize, that.partSize)) {
            return false;
        }
        return Objects.equals(partETag, that.partETag);
    }

    @Override
    public int hashCode() {
        int result = uploadId != null ? uploadId.hashCode() : 0;
        result = 31 * result + (partNumber != null ? partNumber.hashCode() : 0);
        result = 31 * result + (partSize != null ? partSize.hashCode() : 0);
        result = 31 * result + (partETag != null ? partETag.hashCode() : 0);
        return result;
    }

    @Override
    public String toString() {
        return ToString.builder("MultipartUploadEventData")
                       .add("uploadId", uploadId)
                       .add("partNumber", partNumber)
                       .add("partSize", partSize)
                       .add("partETag", partETag)
                       .build();
    }
}
