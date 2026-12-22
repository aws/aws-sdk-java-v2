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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static software.amazon.awssdk.services.s3.internal.crt.DefaultS3CrtAsyncClient.RESPONSE_FILE_OPTION;
import static software.amazon.awssdk.services.s3.internal.crt.DefaultS3CrtAsyncClient.RESPONSE_FILE_PATH;
import static software.amazon.awssdk.services.s3.multipart.S3MultipartExecutionAttribute.MULTIPART_DOWNLOAD_RESUME_CONTEXT;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.crt.s3.S3MetaRequestOptions.ResponseFileOption;
import software.amazon.awssdk.services.s3.internal.crt.S3CrtAsyncClient;
import software.amazon.awssdk.services.s3.internal.multipart.MultipartDownloadResumeContext;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.testutils.RandomTempFile;
import software.amazon.awssdk.transfer.s3.S3TransferManager;
import software.amazon.awssdk.transfer.s3.model.CompletedFileDownload;
import software.amazon.awssdk.transfer.s3.model.DownloadFileRequest;
import software.amazon.awssdk.transfer.s3.model.FileDownload;
import software.amazon.awssdk.transfer.s3.model.ResumableFileDownload;
import software.amazon.awssdk.utils.CompletableFutureUtils;

class CrtTransferManagerPauseAndResumeTest {
    private S3CrtAsyncClient mockS3Crt;
    private S3TransferManager tm;
    private UploadDirectoryHelper uploadDirectoryHelper;
    private DownloadDirectoryHelper downloadDirectoryHelper;
    private TransferManagerConfiguration configuration;
    private File file;

    @BeforeEach
    public void methodSetup() throws IOException {
        file = RandomTempFile.createTempFile("test", UUID.randomUUID().toString());
        Files.write(file.toPath(), RandomStringUtils.randomAlphanumeric(1000).getBytes(StandardCharsets.UTF_8));
        mockS3Crt = mock(S3CrtAsyncClient.class);
        uploadDirectoryHelper = mock(UploadDirectoryHelper.class);
        configuration = mock(TransferManagerConfiguration.class);
        downloadDirectoryHelper = mock(DownloadDirectoryHelper.class);
        tm = new CrtS3TransferManager(configuration, mockS3Crt, false);
    }

    @AfterEach
    public void methodTeardown() {
        file.delete();
        tm.close();
    }

    @Test
    void resumeDownloadFile_shouldSetRangeAccordingly() {
        GetObjectRequest getObjectRequest = getObjectRequest();
        GetObjectResponse response = GetObjectResponse.builder().build();
        Instant s3ObjectLastModified = Instant.now();
        Instant fileLastModified = Instant.ofEpochMilli(file.lastModified());
        HeadObjectResponse headObjectResponse = headObjectResponse(s3ObjectLastModified);

        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest)
                                                                     .destination(file)
                                                                     .build();

        when(mockS3Crt.getObject(any(GetObjectRequest.class), any(AsyncResponseTransformer.class)))
            .thenReturn(CompletableFuture.completedFuture(response));

        when(mockS3Crt.headObject(any(Consumer.class)))
            .thenReturn(CompletableFuture.completedFuture(headObjectResponse));

        CompletedFileDownload completedFileDownload = tm.resumeDownloadFile(r -> r.bytesTransferred(file.length())
                                                                                  .downloadFileRequest(downloadFileRequest)
                                                                                  .fileLastModified(fileLastModified)
                                                                                  .s3ObjectLastModified(s3ObjectLastModified))
                                                        .completionFuture()
                                                        .join();
        assertThat(completedFileDownload.response()).isEqualTo(response);
        verifyActualGetObjectRequest(getObjectRequest, "bytes=1000-2000");
    }

    @Test
    void resumeDownloadFile_headObjectFailed_shouldFail() {
        GetObjectRequest getObjectRequest = getObjectRequest();
        Instant fileLastModified = Instant.ofEpochMilli(file.lastModified());
        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest)
                                                                     .destination(file)
                                                                     .build();
        SdkClientException sdkClientException = SdkClientException.create("failed");
        when(mockS3Crt.headObject(any(Consumer.class)))
            .thenReturn(CompletableFutureUtils.failedFuture(sdkClientException));

        assertThatThrownBy(() -> tm.resumeDownloadFile(r -> r.bytesTransferred(1000l)
                                                             .downloadFileRequest(downloadFileRequest)
                                                             .fileLastModified(fileLastModified)
                                                             .s3ObjectLastModified(Instant.now()))
                                   .completionFuture()
                                   .join()).hasRootCause(sdkClientException);
    }

    @Test
    void resumeDownloadFile_errorShouldNotBeWrapped() {
        GetObjectRequest getObjectRequest = getObjectRequest();
        Instant fileLastModified = Instant.ofEpochMilli(file.lastModified());
        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest)
                                                                     .destination(file)
                                                                     .build();
        Error error = new OutOfMemoryError();
        when(mockS3Crt.headObject(any(Consumer.class)))
            .thenReturn(CompletableFutureUtils.failedFuture(error));

        assertThatThrownBy(() -> tm.resumeDownloadFile(r -> r.bytesTransferred(1000l)
                                                             .downloadFileRequest(downloadFileRequest)
                                                             .fileLastModified(fileLastModified)
                                                             .s3ObjectLastModified(Instant.now()))
                                   .completionFuture()
                                   .join()).hasCauseInstanceOf(Error.class);
    }

    @Test
    void resumeDownloadFile_SdkExceptionShouldNotBeWrapped() {
        GetObjectRequest getObjectRequest = getObjectRequest();
        Instant fileLastModified = Instant.ofEpochMilli(file.lastModified());
        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest)
                                                                     .destination(file)
                                                                     .build();
        SdkException sdkException = SdkException.create("Failed to resume the request", new Throwable());
        when(mockS3Crt.headObject(any(Consumer.class)))
            .thenReturn(CompletableFutureUtils.failedFuture(sdkException));

        assertThatThrownBy(() -> tm.resumeDownloadFile(r -> r.bytesTransferred(1000l)
                                                             .downloadFileRequest(downloadFileRequest)
                                                             .fileLastModified(fileLastModified)
                                                             .s3ObjectLastModified(Instant.now()))
                                   .completionFuture()
                                   .join()).hasCause(sdkException);
    }


    @Test
    public void pauseAfterResumeBeforeHeadSucceeds() throws InterruptedException {
        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest())
                                                                     .destination(file)
                                                                     .build();

        CompletableFuture<?> headFuture = new CompletableFuture<>();
        when(mockS3Crt.headObject(any(Consumer.class))).thenReturn(headFuture);

        ResumableFileDownload originalResumable =
            ResumableFileDownload.builder()
                                 .bytesTransferred(file.length())
                                 .downloadFileRequest(downloadFileRequest)
                                 .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                 .s3ObjectLastModified(Instant.now())
                                 .totalSizeInBytes(2000L)
                                 .build();

        FileDownload fileDownload = tm.resumeDownloadFile(originalResumable);
        ResumableFileDownload newResumable = fileDownload.pause();

        assertThat(newResumable).isEqualTo(originalResumable);
        assertThat(fileDownload.completionFuture()).isCancelled();
        assertThat(headFuture).isCancelled();
    }

    @Test
    void pauseAfterRestartedResumeWrote_shouldNotKeepPausedDownloadContext() throws IOException {
        MultipartDownloadResumeContext pausedContext = new MultipartDownloadResumeContext();
        pausedContext.addCompletedPart(1);
        pausedContext.totalParts(2);
        GetObjectRequest getObjectRequest =
            getObjectRequest().toBuilder()
                              .overrideConfiguration(c -> c.putExecutionAttribute(MULTIPART_DOWNLOAD_RESUME_CONTEXT,
                                                                                  pausedContext))
                              .build();
        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest)
                                                                     .destination(file)
                                                                     .build();

        when(mockS3Crt.getObject(any(GetObjectRequest.class), any(AsyncResponseTransformer.class)))
            .thenReturn(new CompletableFuture<>());
        Instant s3LastModified = Instant.now();
        when(mockS3Crt.headObject(any(Consumer.class)))
            .thenReturn(CompletableFuture.completedFuture(headObjectResponse(s3LastModified)));

        ResumableFileDownload resumable =
            ResumableFileDownload.builder()
                                 .bytesTransferred(file.length())
                                 .downloadFileRequest(downloadFileRequest)
                                 .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                 .s3ObjectLastModified(s3LastModified)
                                 .totalSizeInBytes(2000L)
                                 .completedParts(Collections.singletonList(1))
                                 .build();

        FileDownload restarted = tm.resumeDownloadFile(resumable);
        Files.write(file.toPath(), new byte[100]);
        ResumableFileDownload newResumable = restarted.pause();

        assertThat(newResumable.downloadFileRequest().getObjectRequest().overrideConfiguration().get()
                               .executionAttributes().getAttribute(MULTIPART_DOWNLOAD_RESUME_CONTEXT))
            .isNotSameAs(pausedContext)
            .satisfies(ctx -> assertThat(ctx.completedParts()).isEmpty());
    }

    @Test
    public void pauseAfterResumeAfterHeadBeforeGetSucceeds() throws InterruptedException {
        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest())
                                                                     .destination(file)
                                                                     .build();

        CompletableFuture<?> getFuture = new CompletableFuture<>();
        when(mockS3Crt.getObject(any(GetObjectRequest.class), any(AsyncResponseTransformer.class))).thenReturn(getFuture);

        Instant s3LastModified = Instant.now();
        when(mockS3Crt.headObject(any(Consumer.class)))
            .thenReturn(CompletableFuture.completedFuture(headObjectResponse(s3LastModified)));

        ResumableFileDownload originalResumable =
            ResumableFileDownload.builder()
                                 .bytesTransferred(file.length())
                                 .downloadFileRequest(downloadFileRequest)
                                 .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                 .s3ObjectLastModified(s3LastModified)
                                 .totalSizeInBytes(2000L)
                                 .build();

        FileDownload fileDownload = tm.resumeDownloadFile(originalResumable);
        ResumableFileDownload newResumable = fileDownload.pause();

        assertThat(newResumable.s3ObjectLastModified()).isEqualTo(originalResumable.s3ObjectLastModified());
        assertThat(newResumable.bytesTransferred()).isEqualTo(originalResumable.bytesTransferred());
        assertThat(newResumable.totalSizeInBytes()).isEqualTo(originalResumable.totalSizeInBytes());
        assertThat(newResumable.fileLastModified()).isEqualTo(originalResumable.fileLastModified());

        // The pause token should preserve the original download request so that
        // double-resume computes the correct range offset
        assertThat(newResumable.downloadFileRequest()).isEqualTo(originalResumable.downloadFileRequest());

        assertThat(fileDownload.completionFuture()).isCancelled();
        assertThat(getFuture).isCancelled();
    }


    @Test
    void resumeDownloadFile_objectNotModified_shouldAppendRemainingBytesToDestinationFile() {
        Instant s3ObjectLastModified = Instant.now();
        DownloadFileRequest downloadFileRequest = downloadFileRequest();
        stubGetObject();
        when(mockS3Crt.headObject(any(Consumer.class)))
            .thenReturn(CompletableFuture.completedFuture(headObjectResponse(s3ObjectLastModified, "etag")));

        tm.resumeDownloadFile(r -> r.bytesTransferred(file.length())
                                    .downloadFileRequest(downloadFileRequest)
                                    .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                    .s3ObjectEtag("etag")
                                    .s3ObjectLastModified(s3ObjectLastModified))
          .completionFuture()
          .join();

        GetObjectRequest actualRequest = capturedGetObjectRequest();
        assertThat(actualRequest.range()).isEqualTo("bytes=1000-2000");
        assertThat(responseFileOption(actualRequest)).isEqualTo(ResponseFileOption.CREATE_OR_APPEND);
        assertThat(responseFilePath(actualRequest)).isEqualTo(file.toPath());
    }

    @Test
    void resumeDownloadFile_objectNotModified_shouldSetIfMatchToResumedETag() {
        Instant s3ObjectLastModified = Instant.now();
        DownloadFileRequest downloadFileRequest = downloadFileRequest();
        stubGetObject();
        when(mockS3Crt.headObject(any(Consumer.class)))
            .thenReturn(CompletableFuture.completedFuture(headObjectResponse(s3ObjectLastModified, "etag")));

        tm.resumeDownloadFile(r -> r.bytesTransferred(file.length())
                                    .downloadFileRequest(downloadFileRequest)
                                    .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                    .s3ObjectEtag("etag")
                                    .s3ObjectLastModified(s3ObjectLastModified))
          .completionFuture()
          .join();

        assertThat(capturedGetObjectRequest().ifMatch()).isEqualTo("etag");
    }

    @Test
    void resumeDownloadFile_objectEtagModified_shouldReplaceDestinationFile() {
        Instant s3ObjectLastModified = Instant.now();
        DownloadFileRequest downloadFileRequest = downloadFileRequest();
        stubGetObject();
        when(mockS3Crt.headObject(any(Consumer.class)))
            .thenReturn(CompletableFuture.completedFuture(headObjectResponse(s3ObjectLastModified, "newEtag")));

        tm.resumeDownloadFile(r -> r.bytesTransferred(file.length())
                                    .downloadFileRequest(downloadFileRequest)
                                    .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                    .s3ObjectEtag("originalEtag")
                                    .s3ObjectLastModified(s3ObjectLastModified))
          .completionFuture()
          .join();

        GetObjectRequest actualRequest = capturedGetObjectRequest();
        assertThat(actualRequest.range()).isNull();
        assertThat(responseFileOption(actualRequest)).isEqualTo(ResponseFileOption.CREATE_OR_REPLACE);
    }

    @Test
    void resumeDownloadFile_fileModified_shouldReplaceDestinationFile() {
        Instant s3ObjectLastModified = Instant.now();
        DownloadFileRequest downloadFileRequest = downloadFileRequest();
        stubGetObject();
        when(mockS3Crt.headObject(any(Consumer.class)))
            .thenReturn(CompletableFuture.completedFuture(headObjectResponse(s3ObjectLastModified, "etag")));

        // bytesTransferred no longer matches the length of the file on disk, so the file was modified while paused
        tm.resumeDownloadFile(r -> r.bytesTransferred(file.length() - 1)
                                    .downloadFileRequest(downloadFileRequest)
                                    .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                    .s3ObjectEtag("etag")
                                    .s3ObjectLastModified(s3ObjectLastModified))
          .completionFuture()
          .join();

        GetObjectRequest actualRequest = capturedGetObjectRequest();
        assertThat(actualRequest.range()).isNull();
        assertThat(responseFileOption(actualRequest)).isEqualTo(ResponseFileOption.CREATE_OR_REPLACE);
    }

    @Test
    void resumeDownloadFile_downloadHadCompletedParts_shouldReplaceDestinationFile() {
        // A part-by-part download can leave gaps in the file, and CRT can only append, so it must not be continued.
        Instant s3ObjectLastModified = Instant.now();
        DownloadFileRequest downloadFileRequest = downloadFileRequest();
        stubGetObject();
        when(mockS3Crt.headObject(any(Consumer.class)))
            .thenReturn(CompletableFuture.completedFuture(headObjectResponse(s3ObjectLastModified, "etag")));

        tm.resumeDownloadFile(r -> r.bytesTransferred(file.length())
                                    .downloadFileRequest(downloadFileRequest)
                                    .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                    .s3ObjectEtag("etag")
                                    .s3ObjectLastModified(s3ObjectLastModified)
                                    .completedParts(Arrays.asList(1, 2)))
          .completionFuture()
          .join();

        GetObjectRequest actualRequest = capturedGetObjectRequest();
        assertThat(actualRequest.range()).isNull();
        assertThat(responseFileOption(actualRequest)).isEqualTo(ResponseFileOption.CREATE_OR_REPLACE);
    }

    @Test
    void resumeDownloadFile_resumeContextHasCompletedParts_shouldReplaceDestinationFile() {
        MultipartDownloadResumeContext resumeContext = new MultipartDownloadResumeContext(Collections.singletonList(1), 0L);
        resumeContext.totalParts(2);
        GetObjectRequest getObjectRequest =
            getObjectRequest().toBuilder()
                              .overrideConfiguration(c -> c.putExecutionAttribute(MULTIPART_DOWNLOAD_RESUME_CONTEXT,
                                                                                  resumeContext))
                              .build();
        Instant s3ObjectLastModified = Instant.now();
        stubGetObject();
        when(mockS3Crt.headObject(any(Consumer.class)))
            .thenReturn(CompletableFuture.completedFuture(headObjectResponse(s3ObjectLastModified, "etag")));

        tm.resumeDownloadFile(r -> r.bytesTransferred(file.length())
                                    .downloadFileRequest(d -> d.getObjectRequest(getObjectRequest).destination(file))
                                    .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                    .s3ObjectEtag("etag")
                                    .s3ObjectLastModified(s3ObjectLastModified))
          .completionFuture()
          .join();

        GetObjectRequest actualRequest = capturedGetObjectRequest();
        assertThat(actualRequest.range()).isNull();
        assertThat(responseFileOption(actualRequest)).isEqualTo(ResponseFileOption.CREATE_OR_REPLACE);
    }

    @Test
    void resumeDownloadFile_destinationHoldsEveryByte_shouldCompleteWithoutGetObject() {
        Instant s3ObjectLastModified = Instant.now();
        HeadObjectResponse headObjectResponse = headObjectResponse(s3ObjectLastModified, "etag").toBuilder()
                                                                                                .contentLength(file.length())
                                                                                                .build();
        when(mockS3Crt.headObject(any(Consumer.class))).thenReturn(CompletableFuture.completedFuture(headObjectResponse));

        FileDownload download = tm.resumeDownloadFile(r -> r.bytesTransferred(file.length())
                                                            .downloadFileRequest(downloadFileRequest())
                                                            .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                                            .s3ObjectEtag("etag")
                                                            .s3ObjectLastModified(s3ObjectLastModified));

        assertThat(download.completionFuture()).succeedsWithin(Duration.ofSeconds(10))
                                               .satisfies(completed -> {
                                                   assertThat(completed.response().eTag()).isEqualTo("etag");
                                                   assertThat(completed.response().contentLength()).isEqualTo(file.length());
                                               });
        verify(mockS3Crt, never()).getObject(any(GetObjectRequest.class), any(AsyncResponseTransformer.class));
    }

    @Test
    void resumeDownloadFile_partNumberSet_shouldRestartFromBeginning() {
        GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                                                            .bucket("bucket")
                                                            .key("key")
                                                            .partNumber(3)
                                                            .build();
        GetObjectResponse response = GetObjectResponse.builder().build();
        Instant s3ObjectLastModified = Instant.now();
        Instant fileLastModified = Instant.ofEpochMilli(file.lastModified());
        HeadObjectResponse headObjectResponse = headObjectResponse(s3ObjectLastModified);

        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest)
                                                                     .destination(file)
                                                                     .build();

        when(mockS3Crt.getObject(any(GetObjectRequest.class), any(AsyncResponseTransformer.class)))
            .thenReturn(CompletableFuture.completedFuture(response));

        when(mockS3Crt.headObject(any(Consumer.class)))
            .thenReturn(CompletableFuture.completedFuture(headObjectResponse));

        tm.resumeDownloadFile(r -> r.bytesTransferred(file.length())
                                    .downloadFileRequest(downloadFileRequest)
                                    .fileLastModified(fileLastModified)
                                    .s3ObjectLastModified(s3ObjectLastModified))
          .completionFuture()
          .join();

        GetObjectRequest actualRequest = capturedGetObjectRequest();
        assertThat(actualRequest.partNumber()).isEqualTo(3);
        assertThat(actualRequest.range()).isNull();
        assertThat(responseFileOption(actualRequest)).isEqualTo(ResponseFileOption.CREATE_OR_REPLACE);
    }

    @Test
    void resumeDownloadFile_rangedDownload_shouldSetCorrectResumedRange() {
        long originalRangeStart = 2048;
        long originalRangeEnd = 6143;
        String originalRange = "bytes=" + originalRangeStart + "-" + originalRangeEnd;

        GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                                                            .bucket("bucket")
                                                            .key("key")
                                                            .range(originalRange)
                                                            .build();
        GetObjectResponse response = GetObjectResponse.builder().build();
        Instant s3ObjectLastModified = Instant.now();
        Instant fileLastModified = Instant.ofEpochMilli(file.lastModified());
        HeadObjectResponse headObjectResponse = headObjectResponse(s3ObjectLastModified).toBuilder()
                                                                                        .contentLength(8192L)
                                                                                        .build();

        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest)
                                                                     .destination(file)
                                                                     .build();

        when(mockS3Crt.getObject(any(GetObjectRequest.class), any(AsyncResponseTransformer.class)))
            .thenReturn(CompletableFuture.completedFuture(response));

        when(mockS3Crt.headObject(any(Consumer.class)))
            .thenReturn(CompletableFuture.completedFuture(headObjectResponse));

        CompletedFileDownload completedFileDownload = tm.resumeDownloadFile(r -> r.bytesTransferred(file.length())
                                                                                  .downloadFileRequest(downloadFileRequest)
                                                                                  .fileLastModified(fileLastModified)
                                                                                  .s3ObjectLastModified(s3ObjectLastModified))
                                                        .completionFuture()
                                                        .join();
        assertThat(completedFileDownload.response()).isEqualTo(response);

        // file.length() is 1000 bytes. Resumed range should be (2048+1000)-6143 = bytes=3048-6143
        String expectedRange = "bytes=" + (originalRangeStart + file.length()) + "-" + originalRangeEnd;
        verifyActualGetObjectRequest(getObjectRequest, expectedRange);
    }

    @Test
    void resumeRangedDownload_pauseAfterHead_secondResumeShouldUseCorrectRange() {
        long originalRangeStart = 2048;
        long originalRangeEnd = 6143;
        String originalRange = "bytes=" + originalRangeStart + "-" + originalRangeEnd;

        GetObjectRequest rangedGetRequest = GetObjectRequest.builder()
                                                            .bucket("bucket")
                                                            .key("key")
                                                            .range(originalRange)
                                                            .build();

        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(rangedGetRequest)
                                                                     .destination(file)
                                                                     .build();

        CompletableFuture<?> getFuture = new CompletableFuture<>();
        when(mockS3Crt.getObject(any(GetObjectRequest.class), any(AsyncResponseTransformer.class)))
            .thenReturn(getFuture);

        Instant s3LastModified = Instant.now();
        HeadObjectResponse headObjectResponse = headObjectResponse(s3LastModified).toBuilder().contentLength(8192L).build();
        when(mockS3Crt.headObject(any(Consumer.class)))
            .thenReturn(CompletableFuture.completedFuture(headObjectResponse));

        ResumableFileDownload firstToken = ResumableFileDownload.builder()
                                                                .bytesTransferred(file.length())
                                                                .downloadFileRequest(downloadFileRequest)
                                                                .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                                                .s3ObjectLastModified(s3LastModified)
                                                                .totalSizeInBytes(2000L)
                                                                .build();

        FileDownload firstDownload = tm.resumeDownloadFile(firstToken);
        ResumableFileDownload pauseToken = firstDownload.pause();
        assertThat(pauseToken.downloadFileRequest().getObjectRequest().range()).isEqualTo(originalRange);

        Mockito.reset(mockS3Crt);
        GetObjectResponse response = GetObjectResponse.builder().build();
        when(mockS3Crt.getObject(any(GetObjectRequest.class), any(AsyncResponseTransformer.class)))
            .thenReturn(CompletableFuture.completedFuture(response));
        when(mockS3Crt.headObject(any(Consumer.class)))
            .thenReturn(CompletableFuture.completedFuture(headObjectResponse));

        tm.resumeDownloadFile(pauseToken).completionFuture().join();

        // file.length() is 1000. Expected: bytes=(2048+1000)-6143 = bytes=3048-6143
        String expectedRange = "bytes=" + (originalRangeStart + file.length()) + "-" + originalRangeEnd;
        verifyActualGetObjectRequest(rangedGetRequest, expectedRange);
    }

    private void stubGetObject() {
        when(mockS3Crt.getObject(any(GetObjectRequest.class), any(AsyncResponseTransformer.class)))
            .thenReturn(CompletableFuture.completedFuture(GetObjectResponse.builder().build()));
    }

    private DownloadFileRequest downloadFileRequest() {
        return DownloadFileRequest.builder()
                                  .getObjectRequest(getObjectRequest())
                                  .destination(file)
                                  .build();
    }

    private static ResponseFileOption responseFileOption(GetObjectRequest request) {
        return executionAttributes(request).getAttribute(RESPONSE_FILE_OPTION);
    }

    private static Path responseFilePath(GetObjectRequest request) {
        return executionAttributes(request).getAttribute(RESPONSE_FILE_PATH);
    }

    private static ExecutionAttributes executionAttributes(GetObjectRequest request) {
        return request.overrideConfiguration().orElseThrow(AssertionError::new).executionAttributes();
    }

    private GetObjectRequest capturedGetObjectRequest() {
        ArgumentCaptor<GetObjectRequest> getObjectRequestArgumentCaptor =
            ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(mockS3Crt).getObject(getObjectRequestArgumentCaptor.capture(), any(AsyncResponseTransformer.class));
        return getObjectRequestArgumentCaptor.getValue();
    }

    private void verifyActualGetObjectRequest(GetObjectRequest getObjectRequest, String range) {
        GetObjectRequest actualRequest = capturedGetObjectRequest();
        assertThat(actualRequest.bucket()).isEqualTo(getObjectRequest.bucket());
        assertThat(actualRequest.key()).isEqualTo(getObjectRequest.key());
        assertThat(actualRequest.range()).isEqualTo(range);
    }

    private static GetObjectRequest getObjectRequest() {
        return GetObjectRequest.builder()
                               .key("key")
                               .bucket("bucket")
                               .build();
    }

    private static HeadObjectResponse headObjectResponse(Instant s3ObjectLastModified) {
        return headObjectResponse(s3ObjectLastModified, null);
    }

    private static HeadObjectResponse headObjectResponse(Instant s3ObjectLastModified, String etag) {
        return HeadObjectResponse
            .builder()
            .contentLength(2000L)
            .lastModified(s3ObjectLastModified)
            .eTag(etag)
            .build();
    }

}
