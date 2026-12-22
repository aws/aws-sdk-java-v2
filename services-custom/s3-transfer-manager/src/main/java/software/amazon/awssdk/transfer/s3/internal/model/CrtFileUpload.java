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

import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.crt.CrtRuntimeException;
import software.amazon.awssdk.crt.s3.ResumeToken;
import software.amazon.awssdk.services.s3.internal.crt.S3MetaRequestPauseObservable;
import software.amazon.awssdk.transfer.s3.model.CompletedFileUpload;
import software.amazon.awssdk.transfer.s3.model.FileUpload;
import software.amazon.awssdk.transfer.s3.model.ResumableFileUpload;
import software.amazon.awssdk.transfer.s3.model.UploadFileRequest;
import software.amazon.awssdk.transfer.s3.progress.TransferProgress;
import software.amazon.awssdk.utils.Lazy;
import software.amazon.awssdk.utils.Logger;
import software.amazon.awssdk.utils.ToString;
import software.amazon.awssdk.utils.Validate;

@SdkInternalApi
public final class CrtFileUpload implements FileUpload {
    private static final Logger log = Logger.loggerFor(CrtFileUpload.class);

    private final Lazy<ResumableFileUpload> resumableFileUpload;
    private final CompletableFuture<CompletedFileUpload> completionFuture;
    private final TransferProgress progress;
    private final UploadFileRequest request;
    private final S3MetaRequestPauseObservable observable;
    private final Instant fileLastModified;
    private final long fileLength;

    /**
     * {@code fileLastModified} and {@code fileLength} describe the source file when the upload started.
     */
    public CrtFileUpload(CompletableFuture<CompletedFileUpload> completionFuture,
                         TransferProgress progress,
                         S3MetaRequestPauseObservable observable,
                         UploadFileRequest request,
                         Instant fileLastModified,
                         long fileLength) {
        this.completionFuture = Validate.paramNotNull(completionFuture, "completionFuture");
        this.progress = Validate.paramNotNull(progress, "progress");
        this.observable = Validate.paramNotNull(observable, "observable");
        this.request = Validate.paramNotNull(request, "request");
        this.fileLastModified = Validate.paramNotNull(fileLastModified, "fileLastModified");
        this.fileLength = fileLength;
        this.resumableFileUpload = new Lazy<>(this::doPause);
    }

    @Override
    public ResumableFileUpload pause() {
        return resumableFileUpload.getValue();
    }

    private ResumableFileUpload doPause() {
        // isDone() is read first so that an upload failing between the two reads is not taken for a completed one.
        boolean futureDone = completionFuture.isDone();
        boolean futureCompletedExceptionally = completionFuture.isCompletedExceptionally();
        if (futureDone && !futureCompletedExceptionally) {
            log.debug(() -> "The upload future was completed. There will be no ResumeToken returned.");

            return ResumableFileUpload.builder()
                                      .fileLastModified(fileLastModified)
                                      .fileLength(fileLength)
                                      .uploadFileRequest(request)
                                      .build();
        }

        ResumeToken token = null;
        try {
            token = observable.pause();
        } catch (CrtRuntimeException exception) {
            // CRT throws exception if it is a single part
            if (!exception.errorName.equals("AWS_ERROR_UNSUPPORTED_OPERATION")) {
                throw exception;
            }
        }

        completionFuture.cancel(true);
        if (token == null) {
            // TODO - remove once CRT handles future completed exceptionally to return ResumeToken
            if (futureCompletedExceptionally) {
                log.debug(() -> "The upload future was completed exceptionally and the ResumeToken returned by the "
                                + "S3 MetaRequest was null.");
            } else {
                log.debug(() -> "The upload hasn't started yet or it's a single object upload. There will be no ResumeToken "
                                + "returned");
            }

            return ResumableFileUpload.builder()
                                      .fileLastModified(fileLastModified)
                                      .fileLength(fileLength)
                                      .uploadFileRequest(request)
                                      .build();
        }

        return ResumableFileUpload.builder()
                                  .multipartUploadId(token.getUploadId())
                                  .totalParts(token.getTotalNumParts())
                                  .transferredParts(token.getNumPartsCompleted())
                                  .partSizeInBytes(token.getPartSize())
                                  .fileLastModified(fileLastModified)
                                  .fileLength(fileLength)
                                  .uploadFileRequest(request)
                                  .build();
    }

    @Override
    public CompletableFuture<CompletedFileUpload> completionFuture() {
        return completionFuture;
    }

    @Override
    public TransferProgress progress() {
        return progress;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }

        CrtFileUpload that = (CrtFileUpload) o;

        if (!resumableFileUpload.equals(that.resumableFileUpload)) {
            return false;
        }
        if (!completionFuture.equals(that.completionFuture)) {
            return false;
        }
        if (!progress.equals(that.progress)) {
            return false;
        }
        if (!request.equals(that.request)) {
            return false;
        }
        if (!fileLastModified.equals(that.fileLastModified)) {
            return false;
        }
        if (fileLength != that.fileLength) {
            return false;
        }
        return observable == that.observable;
    }

    @Override
    public int hashCode() {
        int result = resumableFileUpload.hashCode();
        result = 31 * result + completionFuture.hashCode();
        result = 31 * result + progress.hashCode();
        result = 31 * result + request.hashCode();
        result = 31 * result + observable.hashCode();
        result = 31 * result + fileLastModified.hashCode();
        result = 31 * result + Long.hashCode(fileLength);
        return result;
    }

    @Override
    public String toString() {
        return ToString.builder("CrtFileUpload")
                       .add("completionFuture", completionFuture)
                       .add("progress", progress)
                       .add("request", request)
                       .build();
    }
}
