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

package software.amazon.awssdk.transfer.s3.internal;

import static software.amazon.awssdk.services.s3.internal.multipart.MultipartDownloadUtils.multipartDownloadResumeContext;
import static software.amazon.awssdk.services.s3.multipart.S3MultipartExecutionAttribute.COPY_SOURCE_CONTENT_LENGTH_LISTENER;
import static software.amazon.awssdk.services.s3.multipart.S3MultipartExecutionAttribute.JAVA_PROGRESS_LISTENER;
import static software.amazon.awssdk.services.s3.multipart.S3MultipartExecutionAttribute.MULTIPART_DOWNLOAD_RESUME_CONTEXT;
import static software.amazon.awssdk.services.s3.multipart.S3MultipartExecutionAttribute.PAUSE_OBSERVABLE;
import static software.amazon.awssdk.services.s3.multipart.S3MultipartExecutionAttribute.REPORT_PROGRESS_IN_SINGLE_CHUNK;
import static software.amazon.awssdk.services.s3.multipart.S3MultipartExecutionAttribute.RESUME_TOKEN;
import static software.amazon.awssdk.transfer.s3.internal.utils.ResumableRequestConverter.completedDownloadResponse;
import static software.amazon.awssdk.transfer.s3.internal.utils.ResumableRequestConverter.headObjectRequestMutation;
import static software.amazon.awssdk.transfer.s3.internal.utils.ResumableRequestConverter.resumeAction;
import static software.amazon.awssdk.transfer.s3.internal.utils.ResumableRequestConverter.toDownloadFileRequestAndTransformer;

import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.SdkTestInternalApi;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.core.FileTransformerConfiguration;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.internal.async.FileAsyncRequestBody;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.internal.crt.S3CrtDirectBufferPoolStreamMarker;
import software.amazon.awssdk.services.s3.internal.multipart.MultipartDownloadResumeContext;
import software.amazon.awssdk.services.s3.internal.multipart.MultipartS3AsyncClient;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CopyObjectResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.multipart.PauseObservable;
import software.amazon.awssdk.services.s3.multipart.S3ResumeToken;
import software.amazon.awssdk.transfer.s3.S3TransferManager;
import software.amazon.awssdk.transfer.s3.internal.model.DefaultCopy;
import software.amazon.awssdk.transfer.s3.internal.model.DefaultDirectoryDownload;
import software.amazon.awssdk.transfer.s3.internal.model.DefaultDirectoryUpload;
import software.amazon.awssdk.transfer.s3.internal.model.DefaultDownload;
import software.amazon.awssdk.transfer.s3.internal.model.DefaultFileDownload;
import software.amazon.awssdk.transfer.s3.internal.model.DefaultFileUpload;
import software.amazon.awssdk.transfer.s3.internal.model.DefaultPresignedFileDownload;
import software.amazon.awssdk.transfer.s3.internal.model.DefaultUpload;
import software.amazon.awssdk.transfer.s3.internal.progress.DefaultTransferProgress;
import software.amazon.awssdk.transfer.s3.internal.progress.DefaultTransferProgressSnapshot;
import software.amazon.awssdk.transfer.s3.internal.progress.ResumeTransferProgress;
import software.amazon.awssdk.transfer.s3.internal.progress.TransferProgressUpdater;
import software.amazon.awssdk.transfer.s3.internal.utils.ResumableRequestConverter.ResumeAction;
import software.amazon.awssdk.transfer.s3.internal.utils.SseCustomerKeyValidator;
import software.amazon.awssdk.transfer.s3.model.CompletedCopy;
import software.amazon.awssdk.transfer.s3.model.CompletedDownload;
import software.amazon.awssdk.transfer.s3.model.CompletedFileDownload;
import software.amazon.awssdk.transfer.s3.model.CompletedFileUpload;
import software.amazon.awssdk.transfer.s3.model.CompletedUpload;
import software.amazon.awssdk.transfer.s3.model.Copy;
import software.amazon.awssdk.transfer.s3.model.CopyRequest;
import software.amazon.awssdk.transfer.s3.model.DirectoryDownload;
import software.amazon.awssdk.transfer.s3.model.DirectoryUpload;
import software.amazon.awssdk.transfer.s3.model.Download;
import software.amazon.awssdk.transfer.s3.model.DownloadDirectoryRequest;
import software.amazon.awssdk.transfer.s3.model.DownloadFileRequest;
import software.amazon.awssdk.transfer.s3.model.DownloadRequest;
import software.amazon.awssdk.transfer.s3.model.FileDownload;
import software.amazon.awssdk.transfer.s3.model.FileUpload;
import software.amazon.awssdk.transfer.s3.model.PresignedDownloadFileRequest;
import software.amazon.awssdk.transfer.s3.model.PresignedDownloadRequest;
import software.amazon.awssdk.transfer.s3.model.PresignedFileDownload;
import software.amazon.awssdk.transfer.s3.model.ResumableFileDownload;
import software.amazon.awssdk.transfer.s3.model.ResumableFileUpload;
import software.amazon.awssdk.transfer.s3.model.Upload;
import software.amazon.awssdk.transfer.s3.model.UploadDirectoryRequest;
import software.amazon.awssdk.transfer.s3.model.UploadFileRequest;
import software.amazon.awssdk.transfer.s3.model.UploadRequest;
import software.amazon.awssdk.transfer.s3.progress.TransferProgress;
import software.amazon.awssdk.utils.CompletableFutureUtils;
import software.amazon.awssdk.utils.IoUtils;
import software.amazon.awssdk.utils.LogSanitizer;
import software.amazon.awssdk.utils.Logger;
import software.amazon.awssdk.utils.Pair;
import software.amazon.awssdk.utils.Validate;

@SdkInternalApi
class GenericS3TransferManager implements S3TransferManager {
    private static final Logger log = Logger.loggerFor(S3TransferManager.class);
    private static final PauseResumeHelper PAUSE_RESUME_HELPER = new PauseResumeHelper();
    private final S3AsyncClient s3AsyncClient;
    private final UploadDirectoryHelper uploadDirectoryHelper;
    private final DownloadDirectoryHelper downloadDirectoryHelper;
    private final boolean isDefaultS3AsyncClient;

    private final TransferManagerConfiguration transferConfiguration;

    GenericS3TransferManager(TransferManagerConfiguration transferConfiguration,
                             S3AsyncClient s3AsyncClient,
                             boolean isDefaultS3AsyncClient) {
        this.s3AsyncClient = s3AsyncClient;
        this.transferConfiguration = transferConfiguration;
        uploadDirectoryHelper = new UploadDirectoryHelper(transferConfiguration,
                                                          (request, confineToRoot) -> uploadFile(request, confineToRoot));
        ListObjectsHelper listObjectsHelper = new ListObjectsHelper(s3AsyncClient::listObjectsV2);
        downloadDirectoryHelper = new DownloadDirectoryHelper(transferConfiguration,
                                                              listObjectsHelper,
                                                              this::downloadFile);
        this.isDefaultS3AsyncClient = isDefaultS3AsyncClient;
    }

    @SdkTestInternalApi
    GenericS3TransferManager(S3AsyncClient s3AsyncClient,
                             UploadDirectoryHelper uploadDirectoryHelper,
                             TransferManagerConfiguration configuration,
                             DownloadDirectoryHelper downloadDirectoryHelper) {
        this.s3AsyncClient = s3AsyncClient;
        this.isDefaultS3AsyncClient = false;
        this.transferConfiguration = configuration;
        this.uploadDirectoryHelper = uploadDirectoryHelper;
        this.downloadDirectoryHelper = downloadDirectoryHelper;
    }

    @Override
    public Upload upload(UploadRequest uploadRequest) {
        Validate.paramNotNull(uploadRequest, "uploadRequest");

        AsyncRequestBody requestBody = uploadRequest.requestBody();

        CompletableFuture<CompletedUpload> returnFuture = new CompletableFuture<>();

        TransferProgressUpdater progressUpdater = new TransferProgressUpdater(uploadRequest,
                                                                              requestBody.contentLength().orElse(null));
        progressUpdater.transferInitiated();
        boolean multipartEnabled = isS3ClientMultipartEnabled();
        boolean isByteBody = AsyncRequestBody.BodyType.BYTES.getName().equals(requestBody.body());
        // Suppress wrapper progress for byte bodies. All bytes are delivered to the publisher instantly,
        // so wrapper-based progress is misleading (jumps to 100% before data is sent over the wire).
        requestBody = progressUpdater.wrapRequestBody(requestBody, isByteBody);

        progressUpdater.registerCompletion(returnFuture);

        PutObjectRequest putObjectRequest = uploadRequest.putObjectRequest();
        if (multipartEnabled) {
            Consumer<AwsRequestOverrideConfiguration.Builder> attachProgressAttributes =
                b -> b.putExecutionAttribute(JAVA_PROGRESS_LISTENER, progressUpdater.multipartClientProgressListener())
                      .putExecutionAttribute(REPORT_PROGRESS_IN_SINGLE_CHUNK, isByteBody);
            putObjectRequest = attachSdkAttribute(uploadRequest.putObjectRequest(), attachProgressAttributes);
        }

        if (!multipartEnabled && isByteBody) {
            // For in-memory bodies on the non-multipart path, use an intermediate future so we can
            // report progress after the server responds but before completing returnFuture.
            CompletableFuture<CompletedUpload> uploadFuture = new CompletableFuture<>();
            doUpload(putObjectRequest, requestBody, uploadFuture);
            CompletableFutureUtils.forwardExceptionTo(returnFuture, uploadFuture);
            uploadFuture.whenComplete((result, error) -> {
                if (error != null) {
                    returnFuture.completeExceptionally(error);
                } else {
                    uploadRequest.requestBody().contentLength().ifPresent(progressUpdater::incrementBytesTransferred);
                    returnFuture.complete(result);
                }
            });
        } else {
            doUpload(putObjectRequest, requestBody, returnFuture);
        }

        return new DefaultUpload(returnFuture, progressUpdater.progress());
    }

    protected void doUpload(PutObjectRequest putObjectRequest, AsyncRequestBody requestBody,
                    CompletableFuture<CompletedUpload> returnFuture) {
        try {
            assertNotUnsupportedArn(putObjectRequest.bucket(), "upload");

            CompletableFuture<PutObjectResponse> future =
                s3AsyncClient.putObject(putObjectRequest, requestBody);

            // Forward upload cancellation to future
            CompletableFutureUtils.forwardExceptionTo(returnFuture, future);

            CompletableFutureUtils.forwardTransformedResultTo(
                future,
                returnFuture,
                r -> CompletedUpload.builder()
                                    .response(r)
                                    .build());
        } catch (Throwable throwable) {
            returnFuture.completeExceptionally(throwable);
        }
    }

    /**
     * May be overridden by subclasses to provide customized behavior
     */
    @Override
    public FileUpload uploadFile(UploadFileRequest uploadFileRequest) {
        return uploadFile(uploadFileRequest, null);
    }

    /**
     * Uploads a file. If {@code confineToRoot} is not null, the file is read below that directory without following a
     * symbolic link in any path component below it. May be overridden by subclasses to provide customized behavior.
     */
    FileUpload uploadFile(UploadFileRequest uploadFileRequest, Path confineToRoot) {
        Validate.paramNotNull(uploadFileRequest, "uploadFileRequest");

        AsyncRequestBody requestBody =
            FileAsyncRequestBody.builder()
                                .path(uploadFileRequest.source())
                                .confineToRoot(confineToRoot)
                                .build();

        CompletableFuture<CompletedFileUpload> returnFuture = new CompletableFuture<>();

        TransferProgressUpdater progressUpdater = new TransferProgressUpdater(uploadFileRequest,
                                                                              requestBody.contentLength().orElse(null));
        progressUpdater.transferInitiated();
        requestBody = progressUpdater.wrapRequestBody(requestBody, false);

        progressUpdater.registerCompletion(returnFuture);

        PutObjectRequest putObjectRequest = uploadFileRequest.putObjectRequest();
        PauseObservable pauseObservable;
        if (isS3ClientMultipartEnabled()) {
            pauseObservable = new PauseObservable();
            Consumer<AwsRequestOverrideConfiguration.Builder> attachObservableAndListener =
                b -> b.putExecutionAttribute(PAUSE_OBSERVABLE, pauseObservable)
                      .putExecutionAttribute(JAVA_PROGRESS_LISTENER, progressUpdater.multipartClientProgressListener());
            putObjectRequest = attachSdkAttribute(uploadFileRequest.putObjectRequest(), attachObservableAndListener);
        } else {
            pauseObservable = null;
        }

        try {
            assertNotUnsupportedArn(putObjectRequest.bucket(), "upload");

            CompletableFuture<PutObjectResponse> putObjectFuture =
                s3AsyncClient.putObject(putObjectRequest, requestBody);

            // Forward upload cancellation to putObjectFuture
            CompletableFutureUtils.forwardExceptionTo(returnFuture, putObjectFuture);

            CompletableFutureUtils.forwardTransformedResultTo(putObjectFuture, returnFuture,
                                                              r -> CompletedFileUpload.builder()
                                                                                      .response(r)
                                                                                      .build());
        } catch (Throwable throwable) {
            returnFuture.completeExceptionally(throwable);
        }
        return new DefaultFileUpload(returnFuture, progressUpdater.progress(), pauseObservable, uploadFileRequest);
    }

    @Override
    public final FileUpload resumeUploadFile(ResumableFileUpload resumableFileUpload) {
        Validate.paramNotNull(resumableFileUpload, "resumableFileUpload");
        SseCustomerKeyValidator.validateUpload(resumableFileUpload.uploadFileRequest().putObjectRequest());

        boolean fileModified = PAUSE_RESUME_HELPER.fileModified(resumableFileUpload, s3AsyncClient);
        if (fileModified) {
            return uploadFile(resumableFileUpload.uploadFileRequest());
        }

        PAUSE_RESUME_HELPER.validateResumeToken(resumableFileUpload);
        boolean noResumeToken = !PAUSE_RESUME_HELPER.hasResumeToken(resumableFileUpload);
        if (noResumeToken) {
            return uploadFile(resumableFileUpload.uploadFileRequest());
        }

        return doResumeUpload(resumableFileUpload);
    }

    private boolean isS3ClientMultipartEnabled() {
        // TODO use configuration getter when available
        return s3AsyncClient instanceof MultipartS3AsyncClient;
    }


    /**
     * Can be overridden by subclasses to provide different implementation
     */
    FileUpload doResumeUpload(ResumableFileUpload resumableFileUpload) {
        UploadFileRequest uploadFileRequest = resumableFileUpload.uploadFileRequest();
        PutObjectRequest putObjectRequest = uploadFileRequest.putObjectRequest();
        S3ResumeToken s3ResumeToken = s3ResumeToken(resumableFileUpload);

        Consumer<AwsRequestOverrideConfiguration.Builder> attachResumeToken =
            b -> b.putExecutionAttribute(RESUME_TOKEN, s3ResumeToken);

        PutObjectRequest modifiedPutObjectRequest = attachSdkAttribute(putObjectRequest, attachResumeToken);

        return uploadFile(uploadFileRequest.toBuilder()
                                           .putObjectRequest(modifiedPutObjectRequest)
                                           .build());
    }

    private static S3ResumeToken s3ResumeToken(ResumableFileUpload resumableFileUpload) {
        S3ResumeToken.Builder builder = S3ResumeToken.builder();

        builder.uploadId(resumableFileUpload.multipartUploadId().orElse(null));
        if (resumableFileUpload.partSizeInBytes().isPresent()) {
            builder.partSize(resumableFileUpload.partSizeInBytes().getAsLong());
        }
        if (resumableFileUpload.totalParts().isPresent()) {
            builder.totalNumParts(resumableFileUpload.totalParts().getAsLong());
        }
        builder.numPartsCompleted(resumableFileUpload.transferredParts().orElse(0L));

        return builder.build();
    }

    private PutObjectRequest attachSdkAttribute(PutObjectRequest putObjectRequest,
                                                Consumer<AwsRequestOverrideConfiguration.Builder> builderMutation) {
        AwsRequestOverrideConfiguration modifiedRequestOverrideConfig =
            putObjectRequest.overrideConfiguration()
                            .map(o -> o.toBuilder().applyMutation(builderMutation).build())
                            .orElseGet(() -> AwsRequestOverrideConfiguration.builder()
                                                                            .applyMutation(builderMutation)
                                                                            .build());

        return putObjectRequest.toBuilder()
                               .overrideConfiguration(modifiedRequestOverrideConfig)
                               .build();
    }

    private CopyObjectRequest attachSdkAttribute(CopyObjectRequest copyObjectRequest,
                                                 Consumer<AwsRequestOverrideConfiguration.Builder> builderMutation) {
        AwsRequestOverrideConfiguration modifiedRequestOverrideConfig =
            copyObjectRequest.overrideConfiguration()
                             .map(o -> o.toBuilder().applyMutation(builderMutation).build())
                             .orElseGet(() -> AwsRequestOverrideConfiguration.builder()
                                                                             .applyMutation(builderMutation)
                                                                             .build());

        return copyObjectRequest.toBuilder()
                                .overrideConfiguration(modifiedRequestOverrideConfig)
                                .build();
    }

    GetObjectRequest attachSdkAttribute(GetObjectRequest request,
                                        Consumer<AwsRequestOverrideConfiguration.Builder> builderMutation) {
        AwsRequestOverrideConfiguration modifiedRequestOverrideConfig =
            request.overrideConfiguration()
                   .map(o -> o.toBuilder().applyMutation(builderMutation).build())
                   .orElseGet(() -> AwsRequestOverrideConfiguration.builder()
                                                                   .applyMutation(builderMutation)
                                                                   .build());

        return request.toBuilder()
                      .overrideConfiguration(modifiedRequestOverrideConfig)
                      .build();
    }


    @Override
    public final DirectoryUpload uploadDirectory(UploadDirectoryRequest uploadDirectoryRequest) {
        Validate.paramNotNull(uploadDirectoryRequest, "uploadDirectoryRequest");

        try {
            assertNotUnsupportedArn(uploadDirectoryRequest.bucket(), "uploadDirectory");

            return uploadDirectoryHelper.uploadDirectory(uploadDirectoryRequest);
        } catch (Throwable throwable) {
            return new DefaultDirectoryUpload(CompletableFutureUtils.failedFuture(throwable));
        }
    }

    @Override
    public final <ResultT> Download<ResultT> download(DownloadRequest<ResultT> downloadRequest) {
        Validate.paramNotNull(downloadRequest, "downloadRequest");

        AsyncResponseTransformer<GetObjectResponse, ResultT> responseTransformer =
            downloadRequest.responseTransformer();

        CompletableFuture<CompletedDownload<ResultT>> returnFuture = new CompletableFuture<>();

        TransferProgressUpdater progressUpdater = new TransferProgressUpdater(downloadRequest, null);
        progressUpdater.transferInitiated();
        if (responseTransformer instanceof S3CrtDirectBufferPoolStreamMarker) {
            return doDownloadWithDirectBufferPool(downloadRequest, progressUpdater);
        }
        if (isS3ClientMultipartEnabled()) {
            if (responseTransformer.split(b -> b.bufferSizeInBytes(1L)).parallelSplitSupported()) {
                responseTransformer =
                    progressUpdater.wrapForNonSerialFileDownload(responseTransformer, downloadRequest.getObjectRequest());
            } else {
                responseTransformer =
                    progressUpdater.wrapResponseTransformerForMultipartDownload(
                        responseTransformer, downloadRequest.getObjectRequest());
            }
        } else {
            responseTransformer = progressUpdater.wrapResponseTransformer(responseTransformer);
        }
        progressUpdater.registerCompletion(returnFuture);

        try {
            assertNotUnsupportedArn(downloadRequest.getObjectRequest().bucket(), "download");

            CompletableFuture<ResultT> future = s3AsyncClient.getObject(downloadRequest.getObjectRequest(), responseTransformer);

            // Forward download cancellation to future
            CompletableFutureUtils.forwardExceptionTo(returnFuture, future);

            CompletableFutureUtils.forwardTransformedResultTo(future, returnFuture,
                                                              r -> CompletedDownload.builder()
                                                                                    .result(r)
                                                                                    .build());
        } catch (Throwable throwable) {
            returnFuture.completeExceptionally(throwable);
        }

        return new DefaultDownload<>(returnFuture, progressUpdater.progress());
    }

    /**
     * May be overridden by subclasses to provide customized behavior
     */
    <ResultT> Download<ResultT> doDownloadWithDirectBufferPool(DownloadRequest<ResultT> downloadRequest,
                                                               TransferProgressUpdater progressUpdater) {
        return failedDownload(progressUpdater, new UnsupportedOperationException(
            "Direct buffer pool downloads require an S3 CRT async client with a configured direct buffer pool"));
    }

    static <ResultT> Download<ResultT> failedDownload(TransferProgressUpdater progressUpdater, Throwable error) {
        CompletableFuture<CompletedDownload<ResultT>> returnFuture = new CompletableFuture<>();
        progressUpdater.registerCompletion(returnFuture);
        returnFuture.completeExceptionally(error);
        return new DefaultDownload<>(returnFuture, progressUpdater.progress());
    }

    @Override
    public final FileDownload downloadFile(DownloadFileRequest downloadRequest) {
        Validate.paramNotNull(downloadRequest, "downloadFileRequest");
        return doDownloadFile(downloadRequest);
    }

    /**
     * May be overridden by subclasses to provide customized behavior
     */
    FileDownload doDownloadFile(DownloadFileRequest downloadRequest) {
        GetObjectRequest getObjectRequestWithAttributes = attachSdkAttribute(
            downloadRequest.getObjectRequest(),
            b -> b.putExecutionAttribute(MULTIPART_DOWNLOAD_RESUME_CONTEXT, new MultipartDownloadResumeContext()));
        DownloadFileRequest downloadFileRequestWithAttributes =
            downloadRequest.copy(downloadFileRequest -> downloadFileRequest.getObjectRequest(getObjectRequestWithAttributes));

        AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> responseTransformer =
            AsyncResponseTransformer.toFile(downloadFileRequestWithAttributes.destination(),
                                            FileTransformerConfiguration.defaultCreateOrReplaceExisting());

        CompletableFuture<CompletedFileDownload> returnFuture = new CompletableFuture<>();
        TransferProgressUpdater progressUpdater = initiateDownload(
            downloadFileRequestWithAttributes, responseTransformer, returnFuture);

        return new DefaultFileDownload(returnFuture, progressUpdater.progress(), () -> downloadFileRequestWithAttributes, null);
    }

    private TransferProgressUpdater initiateDownload(
        DownloadFileRequest downloadRequest,
        AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> responseTransformer,
        CompletableFuture<CompletedFileDownload> returnFuture) {
        TransferProgressUpdater progressUpdater = new TransferProgressUpdater(downloadRequest, null);
        try {
            progressUpdater.transferInitiated();
            responseTransformer = isS3ClientMultipartEnabled() && downloadRequest.getObjectRequest().range() == null
                                  ? progressUpdater.wrapForNonSerialFileDownload(
                responseTransformer, downloadRequest.getObjectRequest())
                                  : progressUpdater.wrapResponseTransformer(responseTransformer);
            progressUpdater.registerCompletion(returnFuture);

            assertNotUnsupportedArn(downloadRequest.getObjectRequest().bucket(), "download");

            CompletableFuture<GetObjectResponse> future = s3AsyncClient.getObject(
                downloadRequest.getObjectRequest(), responseTransformer);

            // Forward download cancellation to future
            CompletableFutureUtils.forwardExceptionTo(returnFuture, future);

            CompletableFutureUtils.forwardTransformedResultTo(future, returnFuture,
                                                              res -> CompletedFileDownload.builder()
                                                                                          .response(res)
                                                                                          .build());
        } catch (Throwable throwable) {
            returnFuture.completeExceptionally(throwable);
        }
        return progressUpdater;
    }

    @Override
    public final FileDownload resumeDownloadFile(ResumableFileDownload resumableFileDownload) {
        Validate.paramNotNull(resumableFileDownload, "resumableFileDownload");
        SseCustomerKeyValidator.validateDownload(resumableFileDownload.downloadFileRequest().getObjectRequest());
        return doResumeDownloadFile(resumableFileDownload);
    }

    /**
     * May be overridden by subclasses to provide customized behavior
     */
    FileDownload doResumeDownloadFile(ResumableFileDownload resumableFileDownload) {
        // check if the multipart-download was already completed and handle it gracefully.
        Optional<MultipartDownloadResumeContext> optCtx =
            multipartDownloadResumeContext(resumableFileDownload.downloadFileRequest().getObjectRequest());
        if (optCtx.map(MultipartDownloadResumeContext::isComplete).orElse(false)) {
            log.debug(() -> "The multipart download associated to the provided ResumableFileDownload is already completed, "
                            + "nothing to resume");
            return completedDownload(resumableFileDownload, optCtx.get());
        }

        CompletableFuture<CompletedFileDownload> returnFuture = new CompletableFuture<>();
        DownloadFileRequest originalDownloadRequest = resumableFileDownload.downloadFileRequest();
        GetObjectRequest getObjectRequest = originalDownloadRequest.getObjectRequest();
        CompletableFuture<TransferProgress> progressFuture = new CompletableFuture<>();
        CompletableFuture<DownloadFileRequest> newDownloadFileRequestFuture = new CompletableFuture<>();
        AtomicReference<DownloadFileRequest> requestToSaveOnPauseRef = new AtomicReference<>(originalDownloadRequest);
        // Created before the HEAD is sent, so it records the destination file before this resume can write to it.
        DefaultFileDownload fileDownload = new DefaultFileDownload(returnFuture,
                                                                   new ResumeTransferProgress(progressFuture),
                                                                   requestToSaveOnPauseRef::get,
                                                                   resumableFileDownload);

        CompletableFuture<HeadObjectResponse> headFuture = s3AsyncClient.headObject(headObjectRequestMutation(getObjectRequest));

        // Ensure cancellations are forwarded to the head future
        CompletableFutureUtils.forwardExceptionTo(returnFuture, headFuture);

        headFuture.thenAccept(headObjectResponse -> {
            boolean canContinueParts = true;
            ResumeAction resumeAction = resumeAction(resumableFileDownload, headObjectResponse, canContinueParts);
            if (resumeAction == ResumeAction.COMPLETE) {
                completeResumedDownload(resumableFileDownload, headObjectResponse, returnFuture, progressFuture);
                return;
            }
            Pair<DownloadFileRequest, AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>>
                requestPair = toDownloadFileRequestAndTransformer(resumableFileDownload, headObjectResponse,
                                                                  originalDownloadRequest, resumeAction);

            DownloadFileRequest newDownloadFileRequest = requestPair.left();
            requestToSaveOnPauseRef.set(requestToSaveOnPause(originalDownloadRequest, newDownloadFileRequest));
            newDownloadFileRequestFuture.complete(newDownloadFileRequest);
            log.debug(() -> LogSanitizer.escapeControlCharacters("Sending downloadFileRequest " + newDownloadFileRequest));

            TransferProgressUpdater progressUpdater = initiateDownload(newDownloadFileRequest,
                                                                      requestPair.right(),
                                                                      returnFuture);
            progressFuture.complete(progressUpdater.progress());
        }).exceptionally(throwable -> {
            handleException(returnFuture, progressFuture, newDownloadFileRequestFuture, throwable);
            return null;
        });

        return fileDownload;
    }

    /**
     * Returns the request to save in the {@link ResumableFileDownload} if this resumed download is paused again.
     *
     * <p>This is the user's original request rather than {@code newDownloadFileRequest}, because the new request can carry a
     * range and conditions ({@code If-Match}, {@code If-Unmodified-Since}) computed for this resume only, and saving them
     * would break the next resume. The only thing taken from {@code newDownloadFileRequest} is its
     * {@link MultipartDownloadResumeContext}, because that is the context the running download records completed parts in.
     * When the download restarted from the beginning, that is a new context, not the original one. For the CRT-based client,
     * which does not record parts in the context, this only ensures that a restart does not save the original context, which
     * the Java-based client would otherwise use to skip parts when resuming the token.
     */
    DownloadFileRequest requestToSaveOnPause(DownloadFileRequest originalDownloadRequest,
                                             DownloadFileRequest newDownloadFileRequest) {
        MultipartDownloadResumeContext newResumeContext =
            multipartDownloadResumeContext(newDownloadFileRequest.getObjectRequest()).orElse(null);
        MultipartDownloadResumeContext originalResumeContext =
            multipartDownloadResumeContext(originalDownloadRequest.getObjectRequest()).orElse(null);
        // Compare by identity, not equality: a new empty context must not be mistaken for the original one, because only
        // the new one records the parts this download completes.
        if (newResumeContext == null || newResumeContext == originalResumeContext) {
            return originalDownloadRequest;
        }
        return attachResumeContext(originalDownloadRequest, newResumeContext);
    }

    private DownloadFileRequest attachResumeContext(DownloadFileRequest downloadRequest,
                                                    MultipartDownloadResumeContext resumeContext) {
        GetObjectRequest getObjectRequest = attachSdkAttribute(
            downloadRequest.getObjectRequest(),
            b -> b.putExecutionAttribute(MULTIPART_DOWNLOAD_RESUME_CONTEXT, resumeContext));
        return downloadRequest.copy(b -> b.getObjectRequest(getObjectRequest));
    }

    /**
     * Completes a resumed download whose destination file already holds every requested byte, without sending a GET.
     */
    static void completeResumedDownload(ResumableFileDownload resumableFileDownload,
                                        HeadObjectResponse headObjectResponse,
                                        CompletableFuture<CompletedFileDownload> returnFuture,
                                        CompletableFuture<TransferProgress> progressFuture) {
        GetObjectResponse response = completedDownloadResponse(resumableFileDownload, headObjectResponse);
        TransferProgressUpdater progressUpdater = new TransferProgressUpdater(resumableFileDownload.downloadFileRequest(), null);
        progressUpdater.transferInitiated();
        progressUpdater.downloadResponseReceived(response);
        progressUpdater.incrementBytesTransferred(response.contentLength());
        progressUpdater.registerCompletionWithoutEndOfStream(returnFuture);
        progressFuture.complete(progressUpdater.progress());
        returnFuture.complete(CompletedFileDownload.builder().response(response).build());
    }

    private FileDownload completedDownload(ResumableFileDownload resumableFileDownload, MultipartDownloadResumeContext ctx) {
        CompletedFileDownload completedFileDownload = CompletedFileDownload.builder().response(ctx.response()).build();
        // A context paused between recording its last part and adding that part's bytes is complete but counts fewer bytes
        // than the destination file holds.
        long totalBytes = Math.max(ctx.bytesToLastCompletedParts(), resumableFileDownload.bytesTransferred());
        DefaultTransferProgressSnapshot completedProgressSnapshot =
            DefaultTransferProgressSnapshot.builder()
                                           .sdkResponse(ctx.response())
                                           .totalBytes(totalBytes)
                                           .transferredBytes(resumableFileDownload.bytesTransferred())
                                           .build();
        return new DefaultFileDownload(CompletableFuture.completedFuture(completedFileDownload),
                                       new DefaultTransferProgress(completedProgressSnapshot),
                                       resumableFileDownload::downloadFileRequest,
                                       resumableFileDownload);
    }

    static void handleException(CompletableFuture<CompletedFileDownload> returnFuture,
                                CompletableFuture<TransferProgress> progressFuture,
                                CompletableFuture<DownloadFileRequest> newDownloadFileRequestFuture,
                                Throwable throwable) {
        Throwable exceptionCause = throwable instanceof CompletionException ? throwable.getCause() : throwable;

        Throwable propagatedException = exceptionCause instanceof SdkException || exceptionCause instanceof Error
                                        ? exceptionCause
                                        : SdkClientException.create("Failed to resume the request", exceptionCause);

        returnFuture.completeExceptionally(propagatedException);
        progressFuture.completeExceptionally(propagatedException);
        newDownloadFileRequestFuture.completeExceptionally(propagatedException);


    }

    @Override
    public final DirectoryDownload downloadDirectory(DownloadDirectoryRequest downloadDirectoryRequest) {
        Validate.paramNotNull(downloadDirectoryRequest, "downloadDirectoryRequest");

        try {
            assertNotUnsupportedArn(downloadDirectoryRequest.bucket(), "downloadDirectoryRequest");

            return downloadDirectoryHelper.downloadDirectory(downloadDirectoryRequest);
        } catch (Throwable throwable) {
            return new DefaultDirectoryDownload(CompletableFutureUtils.failedFuture(throwable));
        }
    }

    @Override
    public final Copy copy(CopyRequest copyRequest) {
        Validate.paramNotNull(copyRequest, "copyRequest");

        CompletableFuture<CompletedCopy> returnFuture = new CompletableFuture<>();

        // The total size is not known yet. Clients that copy through CopyObjectHelper report it from their HeadObject call
        // through COPY_SOURCE_CONTENT_LENGTH_LISTENER. Other clients ignore these attributes.
        TransferProgressUpdater progressUpdater = new TransferProgressUpdater(copyRequest, null);

        Consumer<AwsRequestOverrideConfiguration.Builder> attachProgressListener =
            b -> b.putExecutionAttribute(JAVA_PROGRESS_LISTENER, progressUpdater.multipartClientProgressListener())
                  .putExecutionAttribute(COPY_SOURCE_CONTENT_LENGTH_LISTENER, progressUpdater::updateTotalBytes);
        CopyObjectRequest copyObjectRequest = attachSdkAttribute(copyRequest.copyObjectRequest(), attachProgressListener);
        copyRequest = copyRequest.toBuilder().copyObjectRequest(copyObjectRequest).build();

        progressUpdater.transferInitiated();
        progressUpdater.registerCompletionWithoutEndOfStream(returnFuture);

        try {
            assertNotUnsupportedArn(copyRequest.copyObjectRequest().sourceBucket(), "copy sourceBucket");
            assertNotUnsupportedArn(copyRequest.copyObjectRequest().destinationBucket(), "copy destinationBucket");

            CompletableFuture<CopyObjectResponse> future =
                s3AsyncClient.copyObject(copyRequest.copyObjectRequest());

            // Forward transfer cancellation to future
            CompletableFutureUtils.forwardExceptionTo(returnFuture, future);

            CompletableFutureUtils.forwardTransformedResultTo(future, returnFuture,
                                                              r -> CompletedCopy.builder()
                                                                                .response(r)
                                                                                .build());
        } catch (Throwable throwable) {
            returnFuture.completeExceptionally(throwable);
        }

        return new DefaultCopy(returnFuture, progressUpdater.progress());
    }

    @Override
    public final PresignedFileDownload downloadFileWithPresignedUrl(PresignedDownloadFileRequest presignedDownloadFileRequest) {
        Validate.paramNotNull(presignedDownloadFileRequest, "presignedDownloadFileRequest");

        AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> responseTransformer =
            AsyncResponseTransformer.toFile(presignedDownloadFileRequest.destination(),
                                            FileTransformerConfiguration.defaultCreateOrReplaceExisting());

        CompletableFuture<CompletedFileDownload> returnFuture = new CompletableFuture<>();

        TransferProgressUpdater progressUpdater = new TransferProgressUpdater(presignedDownloadFileRequest, null);
        progressUpdater.transferInitiated();

        responseTransformer = isS3ClientMultipartEnabled()
                              && presignedDownloadFileRequest.presignedUrlDownloadRequest().range() == null
                              ? progressUpdater.wrapForNonSerialFileDownload(
                                  responseTransformer, GetObjectRequest.builder().build())
                              : progressUpdater.wrapResponseTransformer(responseTransformer);
        progressUpdater.registerCompletion(returnFuture);

        try {
            CompletableFuture<GetObjectResponse> future = s3AsyncClient.presignedUrlExtension().getObject(
                presignedDownloadFileRequest.presignedUrlDownloadRequest(), responseTransformer);

            CompletableFutureUtils.forwardExceptionTo(returnFuture, future);
            CompletableFutureUtils.forwardTransformedResultTo(future, returnFuture,
                                                              res -> CompletedFileDownload.builder()
                                                                                          .response(res)
                                                                                          .build());
        } catch (Throwable throwable) {
            returnFuture.completeExceptionally(throwable);
        }

        return new DefaultPresignedFileDownload(returnFuture, progressUpdater.progress());
    }

    @Override
    public final <ResultT> Download<ResultT> downloadWithPresignedUrl(
        PresignedDownloadRequest<ResultT> presignedDownloadRequest) {
        Validate.paramNotNull(presignedDownloadRequest, "presignedDownloadRequest");

        AsyncResponseTransformer<GetObjectResponse, ResultT> responseTransformer =
            presignedDownloadRequest.responseTransformer();

        CompletableFuture<CompletedDownload<ResultT>> returnFuture = new CompletableFuture<>();

        TransferProgressUpdater progressUpdater = new TransferProgressUpdater(presignedDownloadRequest, null);
        progressUpdater.transferInitiated();

        responseTransformer = isS3ClientMultipartEnabled()
                              && presignedDownloadRequest.presignedUrlDownloadRequest().range() == null
                              ? progressUpdater.wrapForNonSerialFileDownload(
                                  responseTransformer, GetObjectRequest.builder().build())
                              : progressUpdater.wrapResponseTransformer(responseTransformer);
        progressUpdater.registerCompletion(returnFuture);

        try {
            CompletableFuture<ResultT> future = s3AsyncClient.presignedUrlExtension().getObject(
                presignedDownloadRequest.presignedUrlDownloadRequest(), responseTransformer);

            CompletableFutureUtils.forwardExceptionTo(returnFuture, future);
            CompletableFutureUtils.forwardTransformedResultTo(future, returnFuture,
                                                              r -> CompletedDownload.builder()
                                                                                    .result(r)
                                                                                    .build());
        } catch (Throwable throwable) {
            returnFuture.completeExceptionally(throwable);
        }

        return new DefaultDownload<>(returnFuture, progressUpdater.progress());
    }

    @Override
    public final void close() {
        if (isDefaultS3AsyncClient) {
            IoUtils.closeQuietly(s3AsyncClient, log.logger());
        }
        IoUtils.closeQuietly(transferConfiguration, log.logger());
    }

    protected static void assertNotUnsupportedArn(String bucket, String operation) {
        if (bucket == null) {
            return;
        }

        if (!bucket.startsWith("arn:")) {
            return;
        }

        if (isObjectLambdaArn(bucket)) {
            String error = String.format("%s does not support S3 Object Lambda resources", operation);
            throw new IllegalArgumentException(error);
        }
    }

    private static boolean isObjectLambdaArn(String arn) {
        return arn.contains(":s3-object-lambda");
    }
}
