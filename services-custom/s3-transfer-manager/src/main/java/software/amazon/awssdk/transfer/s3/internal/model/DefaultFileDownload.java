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

package software.amazon.awssdk.transfer.s3.internal.model;

import static software.amazon.awssdk.transfer.s3.internal.utils.FileUtils.fileNotModified;

import java.io.File;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.services.s3.internal.multipart.MultipartDownloadUtils;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.transfer.s3.model.CompletedFileDownload;
import software.amazon.awssdk.transfer.s3.model.DownloadFileRequest;
import software.amazon.awssdk.transfer.s3.model.FileDownload;
import software.amazon.awssdk.transfer.s3.model.ResumableFileDownload;
import software.amazon.awssdk.transfer.s3.progress.TransferProgress;
import software.amazon.awssdk.transfer.s3.progress.TransferProgressSnapshot;
import software.amazon.awssdk.utils.ContentRangeParser;
import software.amazon.awssdk.utils.Lazy;
import software.amazon.awssdk.utils.ToString;
import software.amazon.awssdk.utils.Validate;

@SdkInternalApi
public final class DefaultFileDownload implements FileDownload {
    private final CompletableFuture<CompletedFileDownload> completionFuture;
    private final Lazy<ResumableFileDownload> resumableFileDownload;
    private final TransferProgress progress;
    private final Supplier<DownloadFileRequest> requestSupplier;
    private final ResumableFileDownload resumedDownload;
    private final long destinationLengthAtResume;
    private final Instant destinationLastModifiedAtResume;

    public DefaultFileDownload(CompletableFuture<CompletedFileDownload> completedFileDownloadFuture,
                               TransferProgress progress,
                               Supplier<DownloadFileRequest> requestSupplier,
                               ResumableFileDownload resumedDownload) {
        this.completionFuture = Validate.paramNotNull(completedFileDownloadFuture, "completedFileDownloadFuture");
        this.progress = Validate.paramNotNull(progress, "progress");
        this.requestSupplier = Validate.paramNotNull(requestSupplier, "requestSupplier");
        this.resumableFileDownload = new Lazy<>(this::doPause);
        this.resumedDownload = resumedDownload;
        File destination = resumedDownload == null ? null : resumedDownload.downloadFileRequest().destination().toFile();
        this.destinationLengthAtResume = destination == null ? 0 : destination.length();
        this.destinationLastModifiedAtResume = destination == null ? null : Instant.ofEpochMilli(destination.lastModified());
    }

    @Override
    public TransferProgress progress() {
        return progress;
    }

    @Override
    public ResumableFileDownload pause() {
        return resumableFileDownload.getValue();
    }

    private ResumableFileDownload doPause() {
        completionFuture.cancel(true);

        // If the destination file is unchanged since this resume started, nothing has been written to it, so the resumed
        // token is still accurate for it, including its completed parts. Returning it means the next resume decides from the
        // same token this resume used.
        if (resumedDownload != null
            && fileNotModified(destinationLengthAtResume, destinationLastModifiedAtResume,
                               resumedDownload.downloadFileRequest().destination())) {
            return resumedDownload;
        }

        Instant s3objectLastModified = null;
        String s3objectEtag = null;
        Long totalSizeInBytes = null;
        TransferProgressSnapshot snapshot = progress.snapshot();

        if (snapshot.sdkResponse().isPresent() && snapshot.sdkResponse().get() instanceof GetObjectResponse) {
            GetObjectResponse getObjectResponse = (GetObjectResponse) snapshot.sdkResponse().get();
            s3objectLastModified = getObjectResponse.lastModified();
            s3objectEtag = getObjectResponse.eTag();
            totalSizeInBytes = getObjectResponse.contentLength();
        } else if (resumedDownload != null) {
            s3objectLastModified = resumedDownload.s3ObjectLastModified().orElse(null);
            s3objectEtag = resumedDownload.s3ObjectEtag().orElse(null);
            totalSizeInBytes = resumedDownload.totalSizeInBytes().isPresent() ? resumedDownload.totalSizeInBytes().getAsLong()
                                                                              : null;
        }

        DownloadFileRequest request = requestSupplier.get();
        File destination = request.destination().toFile();
        long length = destination.length();
        Instant fileLastModified = Instant.ofEpochMilli(destination.lastModified());
        List<Integer> completedParts = MultipartDownloadUtils.completedParts(request.getObjectRequest());
        // Must run after reading the file length, because bytes can still arrive during the pause.
        if (completionFuture.isCompletedExceptionally() && completedParts.isEmpty() && hasUnresumableFile(length)) {
            // Without a last-modified time, a resume downloads the object from the beginning.
            s3objectLastModified = null;
        }
        return ResumableFileDownload.builder()
                                    .downloadFileRequest(request)
                                    .s3ObjectLastModified(s3objectLastModified)
                                    .s3ObjectEtag(s3objectEtag)
                                    .fileLastModified(fileLastModified)
                                    .bytesTransferred(length)
                                    .totalSizeInBytes(totalSizeInBytes)
                                    .completedParts(completedParts)
                                    .build();
    }

    /**
     * Returns true if the destination file can contain old data, or data that failed checksum validation.
     * <p>
     * If the first part of a multipart download is retried, for example after a dropped connection or a failed file open, the
     * retry writes to the file without clearing it. Until the retry catches up, the rest of the file can be old data, so a resume
     * has to restart.
     */
    private boolean hasUnresumableFile(long fileLength) {
        TransferProgressSnapshot snapshot = progress.snapshot();
        long transferredBytes = snapshot.transferredBytes();
        Optional<GetObjectResponse> response = snapshot.sdkResponse()
                                                       .filter(GetObjectResponse.class::isInstance)
                                                       .map(GetObjectResponse.class::cast);
        boolean startsAtFirstByte = response.flatMap(r -> ContentRangeParser.range(r.contentRange()))
                                            .map(range -> range.left() == 0)
                                            .orElse(true);
        long bytesBeforeResume = resumedDownload == null ? 0 : resumedDownload.bytesTransferred();
        if (response.filter(r -> Objects.equals(r.contentLength(), fileLength - bytesBeforeResume)).isPresent()) {
            // The download failed after writing the response (for example, a checksum mismatch), so the file is not reusable.
            return true;
        }
        if (transferredBytes == 0) {
            // A retry resets the count, but a ranged resume still has the bytes downloaded before the pause.
            return resumedDownload == null || startsAtFirstByte;
        }
        // The first part of a multipart download can fail checksum validation before the rest of the object is requested.
        boolean receivedWholeResponse = response.filter(r -> Objects.equals(r.contentLength(), transferredBytes)).isPresent();
        // A ranged resume adds to the bytes downloaded before the pause, so a longer file is expected.
        return receivedWholeResponse || (startsAtFirstByte && fileLength > transferredBytes);
    }

    @Override
    public CompletableFuture<CompletedFileDownload> completionFuture() {
        return completionFuture;
    }

    @Override
    public String toString() {
        return ToString.builder("DefaultFileDownload")
                       .add("completionFuture", completionFuture)
                       .add("progress", progress)
                       .add("request", requestSupplier.get())
                       .build();
    }
}
