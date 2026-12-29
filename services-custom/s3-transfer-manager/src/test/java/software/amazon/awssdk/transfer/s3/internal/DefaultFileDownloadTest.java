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
import static software.amazon.awssdk.services.s3.multipart.S3MultipartExecutionAttribute.MULTIPART_DOWNLOAD_RESUME_CONTEXT;

import com.google.common.jimfs.Jimfs;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import software.amazon.awssdk.services.s3.internal.multipart.MultipartDownloadResumeContext;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.transfer.s3.internal.model.DefaultFileDownload;
import software.amazon.awssdk.transfer.s3.internal.progress.DefaultTransferProgressSnapshot;
import software.amazon.awssdk.transfer.s3.internal.progress.ResumeTransferProgress;
import software.amazon.awssdk.transfer.s3.model.CompletedFileDownload;
import software.amazon.awssdk.transfer.s3.model.DownloadFileRequest;
import software.amazon.awssdk.transfer.s3.model.ResumableFileDownload;
import software.amazon.awssdk.transfer.s3.progress.TransferProgress;
import software.amazon.awssdk.utils.CompletableFutureUtils;

class DefaultFileDownloadTest {
    private static final long OBJECT_CONTENT_LENGTH = 1024L;
    private static FileSystem fileSystem;
    private static File file;

    @BeforeAll
    public static void setUp() throws IOException {
        fileSystem = Jimfs.newFileSystem();
        file = File.createTempFile("test", UUID.randomUUID().toString());
        Files.write(file.toPath(), RandomStringUtils.random(2000).getBytes(StandardCharsets.UTF_8));
    }

    @AfterAll
    public static void tearDown() throws IOException {
        file.delete();
    }

    @Test
    void pause_shouldReturnCorrectly() {
        CompletableFuture<CompletedFileDownload> future =
            new CompletableFuture<>();
        TransferProgress transferProgress = Mockito.mock(TransferProgress.class);
        GetObjectResponse sdkResponse = getObjectResponse();

        Mockito.when(transferProgress.snapshot()).thenReturn(DefaultTransferProgressSnapshot.builder()
                                                                                            .transferredBytes(file.length())
                                                                                            .sdkResponse(sdkResponse)
                                                                                            .build());

        DownloadFileRequest request = getDownloadFileRequest();

        DefaultFileDownload fileDownload = new DefaultFileDownload(future,
                                                                   transferProgress,
                                                                   () -> request,
                                                                   null);

        ResumableFileDownload pause = fileDownload.pause();
        assertThat(pause.downloadFileRequest()).isEqualTo(request);
        assertThat(pause.bytesTransferred()).isEqualTo(file.length());
        assertThat(pause.s3ObjectLastModified()).hasValue(sdkResponse.lastModified());
        assertThat(pause.totalSizeInBytes()).hasValue(sdkResponse.contentLength());
    }

    @Test
    void pause_transferAlreadyFinished_shouldReturnNormally() {
        GetObjectResponse getObjectResponse = getObjectResponse();
        CompletableFuture<CompletedFileDownload> future =
            CompletableFuture.completedFuture(CompletedFileDownload.builder()
                                                                   .response(getObjectResponse)
                                                                   .build());
        TransferProgress transferProgress = Mockito.mock(TransferProgress.class);
        Mockito.when(transferProgress.snapshot()).thenReturn(DefaultTransferProgressSnapshot.builder()
                                                                                            .transferredBytes(OBJECT_CONTENT_LENGTH)
                                                                                            .totalBytes(OBJECT_CONTENT_LENGTH)
                                                                                            .sdkResponse(getObjectResponse)
                                                                                            .build());

        DefaultFileDownload fileDownload = new DefaultFileDownload(future,
                                                                   transferProgress,
                                                                   this::getDownloadFileRequest,
                                                                   null);
        ResumableFileDownload resumableFileDownload = fileDownload.pause();
        assertThat(resumableFileDownload.bytesTransferred()).isEqualTo(file.length());
        assertThat(resumableFileDownload.totalSizeInBytes()).hasValue(OBJECT_CONTENT_LENGTH);
        assertThat(resumableFileDownload.s3ObjectLastModified()).hasValue(getObjectResponse.lastModified());
    }

    @Test
    void pause_resumedDownloadBeforeWritingToFile_shouldReturnResumedToken() throws IOException {
        File destination = destinationWithContent(1000);
        // The file was touched while the download was paused, so the token no longer matches it and resuming restarts.
        ResumableFileDownload resumedDownload =
            resumedDownloadWithCompletedParts(destination, Instant.ofEpochMilli(destination.lastModified()).minusSeconds(5));
        DefaultFileDownload fileDownload = resumedFileDownload(resumedDownload, getObjectResponse());

        ResumableFileDownload pause = fileDownload.pause();

        assertThat(pause).isSameAs(resumedDownload);
    }

    @Test
    void pause_resumedDownloadAfterWritingToFile_shouldDescribeTheFile() throws IOException {
        File destination = destinationWithContent(1000);
        ResumableFileDownload resumedDownload =
            resumedDownloadWithCompletedParts(destination, Instant.ofEpochMilli(destination.lastModified()));
        DefaultFileDownload fileDownload = resumedFileDownload(resumedDownload, getObjectResponse());
        Files.write(destination.toPath(), new byte[1500]);

        ResumableFileDownload pause = fileDownload.pause();

        assertThat(pause.bytesTransferred()).isEqualTo(1500L);
        assertThat(pause.completedParts()).isEmpty();
        assertThat(pause.s3ObjectLastModified()).isEmpty();
    }

    @ParameterizedTest(name = "bytes transferred when the file length is read: {0}")
    @ValueSource(longs = {0L, OBJECT_CONTENT_LENGTH})
    void pause_noneOrAllBytesTransferred_shouldOmitLastModified(long transferredBytes) {
        DefaultTransferProgressSnapshot.Builder snapshot = DefaultTransferProgressSnapshot.builder()
                                                                                          .totalBytes(OBJECT_CONTENT_LENGTH)
                                                                                          .sdkResponse(rangedResponse());
        TransferProgress transferProgress = Mockito.mock(TransferProgress.class);
        Mockito.when(transferProgress.snapshot()).thenReturn(snapshot.transferredBytes(1L).build(),
                                                             snapshot.transferredBytes(transferredBytes).build());

        ResumableFileDownload pause = new DefaultFileDownload(new CompletableFuture<>(), transferProgress,
                                                              this::getDownloadFileRequest, null).pause();

        assertThat(pause.s3ObjectLastModified()).isEmpty();
    }

    @ParameterizedTest(name = "file length: {0}")
    @ValueSource(longs = {501L, OBJECT_CONTENT_LENGTH, OBJECT_CONTENT_LENGTH + 1})
    void pause_fileLongerThanBytesTransferred_shouldOmitLastModified(long fileLength) throws IOException {
        ResumableFileDownload pause = pauseWithFileLength(fileLength, getObjectResponse());

        assertThat(pause.s3ObjectLastModified()).isEmpty();
    }

    @Test
    void pause_rangedResumeWithFileLongerThanBytesTransferred_shouldKeepLastModified() throws IOException {
        GetObjectResponse rangedResponse = rangedResponse();

        ResumableFileDownload pause = pauseRangedResume(5500, 500, rangedResponse);

        assertThat(pause.s3ObjectLastModified()).hasValue(rangedResponse.lastModified());
    }

    @ParameterizedTest(name = "bytes transferred by the last attempt: {0}")
    @ValueSource(longs = {0L, 1L, OBJECT_CONTENT_LENGTH - 1})
    void pause_rangedResumeRetriedAfterReceivingAllBytes_shouldOmitLastModified(long transferredBytes) throws IOException {
        ResumableFileDownload pause = pauseRangedResume(5000 + (int) OBJECT_CONTENT_LENGTH, transferredBytes, rangedResponse());

        assertThat(pause.s3ObjectLastModified()).isEmpty();
    }

    @Test
    void pause_rangedResumeOneByteShort_shouldKeepLastModified() throws IOException {
        GetObjectResponse rangedResponse = rangedResponse();

        ResumableFileDownload pause = pauseRangedResume(5000 + (int) OBJECT_CONTENT_LENGTH - 1, 1, rangedResponse);

        assertThat(pause.s3ObjectLastModified()).hasValue(rangedResponse.lastModified());
    }

    @Test
    void pause_rangedResumeRetriedWithoutReceivingBytes_shouldKeepLastModified() throws IOException {
        GetObjectResponse rangedResponse = rangedResponse();

        ResumableFileDownload pause = pauseRangedResume(5500, 0, rangedResponse);

        assertThat(pause.s3ObjectLastModified()).hasValue(rangedResponse.lastModified());
    }

    @Test
    void pause_failedAfterReceivingAllBytesWithCompletedParts_shouldKeepLastModified() {
        GetObjectResponse sdkResponse = getObjectResponse();
        TransferProgress transferProgress = Mockito.mock(TransferProgress.class);
        Mockito.when(transferProgress.snapshot()).thenReturn(DefaultTransferProgressSnapshot.builder()
                                                                                            .transferredBytes(1000L)
                                                                                            .totalBytes(1000L)
                                                                                            .sdkResponse(sdkResponse)
                                                                                            .build());
        MultipartDownloadResumeContext resumeContext = new MultipartDownloadResumeContext(Arrays.asList(1, 2), 500L);
        DownloadFileRequest request = getDownloadFileRequest().copy(
            d -> d.getObjectRequest(g -> g.overrideConfiguration(
                c -> c.putExecutionAttribute(MULTIPART_DOWNLOAD_RESUME_CONTEXT, resumeContext))));

        ResumableFileDownload pause = new DefaultFileDownload(CompletableFutureUtils.failedFuture(new IOException()),
                                                              transferProgress, () -> request, null).pause();

        assertThat(pause.s3ObjectLastModified()).hasValue(sdkResponse.lastModified());
        assertThat(pause.completedParts()).containsExactly(1, 2);
    }

    @Test
    void pauseTwice_shouldReturnTheSame() {
        CompletableFuture<CompletedFileDownload> future =
            new CompletableFuture<>();
        TransferProgress transferProgress = Mockito.mock(TransferProgress.class);
        Mockito.when(transferProgress.snapshot()).thenReturn(DefaultTransferProgressSnapshot.builder()
                                                                                            .transferredBytes(1000L)
                                                                                            .build());
        DownloadFileRequest request = getDownloadFileRequest();

        DefaultFileDownload fileDownload = new DefaultFileDownload(future,
                                                                   transferProgress,
                                                                   () -> request,
                                                                   null);

        ResumableFileDownload resumableFileDownload = fileDownload.pause();
        ResumableFileDownload resumableFileDownload2 = fileDownload.pause();

        assertThat(resumableFileDownload).isEqualTo(resumableFileDownload2);
    }

    @Test
    void progress_progressNotFinished_shouldReturnDefaultProgress() {
        CompletableFuture<CompletedFileDownload> completedFileDownloadFuture =
            new CompletableFuture<>();

        CompletableFuture<TransferProgress> progressFuture =
            new CompletableFuture<>();

        CompletableFuture<DownloadFileRequest> requestFuture =
            new CompletableFuture<>();
        DefaultTransferProgressSnapshot snapshot = DefaultTransferProgressSnapshot.builder()
                                                                               .transferredBytes(1000L)
                                                                               .build();
        TransferProgress transferProgress = Mockito.mock(TransferProgress.class);
        Mockito.when(transferProgress.snapshot()).thenReturn(snapshot);
        DefaultFileDownload fileDownload = new DefaultFileDownload(completedFileDownloadFuture,
                                                                   new ResumeTransferProgress(progressFuture),
                                                                   () -> requestFuture.getNow(null),
                                                                   null);

        assertThat(fileDownload.progress().snapshot()).isEqualTo(DefaultTransferProgressSnapshot.builder()
                                                                                                .transferredBytes(0L)
                                                                                                .build());

        progressFuture.complete(transferProgress);
        assertThat(fileDownload.progress().snapshot()).isEqualTo(snapshot);
    }

    private static ResumableFileDownload pauseWithFileLength(long fileLength, GetObjectResponse response) throws IOException {
        File destination = destinationWithContent((int) fileLength);
        TransferProgress transferProgress = Mockito.mock(TransferProgress.class);
        Mockito.when(transferProgress.snapshot()).thenReturn(DefaultTransferProgressSnapshot.builder()
                                                                                            .transferredBytes(500L)
                                                                                            .totalBytes(OBJECT_CONTENT_LENGTH)
                                                                                            .sdkResponse(response)
                                                                                            .build());
        DownloadFileRequest request = DownloadFileRequest.builder()
                                                         .getObjectRequest(g -> g.bucket("BUCKET").key("KEY"))
                                                         .destination(destination)
                                                         .build();
        return new DefaultFileDownload(new CompletableFuture<>(), transferProgress, () -> request, null).pause();
    }

    /** Resumes with 5000 bytes on disk, and pauses when the file holds {@code fileLength} bytes. */
    private static ResumableFileDownload pauseRangedResume(int fileLength, long transferredBytes, GetObjectResponse response)
        throws IOException {
        File destination = destinationWithContent(5000);
        ResumableFileDownload resumedDownload =
            resumedDownloadWithCompletedParts(destination, Instant.ofEpochMilli(destination.lastModified()));
        DefaultFileDownload fileDownload = resumedFileDownload(resumedDownload, response, transferredBytes);
        Files.write(destination.toPath(), new byte[fileLength]);
        return fileDownload.pause();
    }

    private static File destinationWithContent(int length) throws IOException {
        File destination = File.createTempFile("test", UUID.randomUUID().toString());
        destination.deleteOnExit();
        Files.write(destination.toPath(), new byte[length]);
        return destination;
    }

    private static ResumableFileDownload resumedDownloadWithCompletedParts(File destination, Instant fileLastModified) {
        return ResumableFileDownload.builder()
                                    .downloadFileRequest(r -> r.getObjectRequest(g -> g.bucket("BUCKET").key("KEY"))
                                                               .destination(destination))
                                    .bytesTransferred(destination.length())
                                    .fileLastModified(fileLastModified)
                                    .completedParts(Arrays.asList(1, 3))
                                    .build();
    }

    private static DefaultFileDownload resumedFileDownload(ResumableFileDownload resumedDownload,
                                                           GetObjectResponse response) {
        return resumedFileDownload(resumedDownload, response, 0L);
    }

    private static DefaultFileDownload resumedFileDownload(ResumableFileDownload resumedDownload,
                                                           GetObjectResponse response,
                                                           long transferredBytes) {
        TransferProgress transferProgress = Mockito.mock(TransferProgress.class);
        Mockito.when(transferProgress.snapshot()).thenReturn(DefaultTransferProgressSnapshot.builder()
                                                                                            .transferredBytes(transferredBytes)
                                                                                            .sdkResponse(response)
                                                                                            .build());
        return new DefaultFileDownload(new CompletableFuture<>(), transferProgress, resumedDownload::downloadFileRequest,
                                       resumedDownload);
    }

    private DownloadFileRequest getDownloadFileRequest() {
        return DownloadFileRequest.builder()
                                  .destination(file)
                                  .getObjectRequest(GetObjectRequest.builder().key("KEY").bucket("BUCKET").build())
                                  .build();
    }

    private GetObjectResponse rangedResponse() {
        return getObjectResponse().copy(r -> r.contentRange("bytes 5000-6023/6024"));
    }

    private GetObjectResponse getObjectResponse() {
        return GetObjectResponse.builder()
                                .lastModified(Instant.now())
                                .contentLength(OBJECT_CONTENT_LENGTH)
                                .build();
    }

}