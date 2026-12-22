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
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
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
import java.util.stream.Stream;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;
import software.amazon.awssdk.services.s3.internal.multipart.MultipartDownloadResumeContext;
import software.amazon.awssdk.services.s3.internal.multipart.MultipartDownloadUtils;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.transfer.s3.internal.model.DefaultFileDownload;
import software.amazon.awssdk.transfer.s3.internal.progress.DefaultTransferProgressSnapshot;
import software.amazon.awssdk.transfer.s3.internal.progress.ResumeTransferProgress;
import software.amazon.awssdk.transfer.s3.model.CompletedFileDownload;
import software.amazon.awssdk.transfer.s3.model.DownloadFileRequest;
import software.amazon.awssdk.transfer.s3.model.ResumableFileDownload;
import software.amazon.awssdk.transfer.s3.progress.TransferProgress;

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
                                                                                            .transferredBytes(1000L)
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
        GetObjectResponse getObjectResponse = GetObjectResponse.builder()
                                                               .contentLength(OBJECT_CONTENT_LENGTH)
                                                               .build();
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
    }

    static Stream<Arguments> latestResponses() {
        return Stream.of(
            // description, range, part number, Content-Range and Content-Length of the latest response, expected total size
            Arguments.of("part of a multipart download", null, null, "bytes 4096-8191/8192", 4096L, 8192L),
            Arguments.of("resumed range", "bytes=2048-6143", null, "bytes 3072-6143/8192", 3072L, 4096L),
            Arguments.of("resumed range past the object end", "bytes=2048-99999", null, "bytes 4096-8191/8192", 4096L, 6144L),
            Arguments.of("part number", null, 2, "bytes 4096-8191/8192", 4096L, 4096L));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("latestResponses")
    void pause_shouldRecordSizeOfCompletedFileAsTotalSize(String description, String range, Integer partNumber,
                                                          String contentRange, long contentLength, long expectedTotalSize) {
        GetObjectResponse latestResponse = GetObjectResponse.builder()
                                                            .contentRange(contentRange)
                                                            .contentLength(contentLength)
                                                            .build();
        TransferProgress transferProgress = Mockito.mock(TransferProgress.class);
        Mockito.when(transferProgress.snapshot()).thenReturn(DefaultTransferProgressSnapshot.builder()
                                                                                            .transferredBytes(contentLength)
                                                                                            .sdkResponse(latestResponse)
                                                                                            .build());
        DownloadFileRequest request =
            DownloadFileRequest.builder()
                               .destination(file)
                               .getObjectRequest(g -> g.bucket("BUCKET").key("KEY").range(range).partNumber(partNumber))
                               .build();

        ResumableFileDownload pause = new DefaultFileDownload(new CompletableFuture<>(), transferProgress, () -> request, null)
            .pause();

        assertThat(pause.totalSizeInBytes()).hasValue(expectedTotalSize);
    }

    @Test
    void pause_emptyObjectDownloaded_shouldOmitTotalSize() {
        GetObjectResponse response = GetObjectResponse.builder().contentLength(0L).build();
        TransferProgress transferProgress = Mockito.mock(TransferProgress.class);
        Mockito.when(transferProgress.snapshot()).thenReturn(DefaultTransferProgressSnapshot.builder()
                                                                                            .transferredBytes(0L)
                                                                                            .totalBytes(0L)
                                                                                            .sdkResponse(response)
                                                                                            .build());
        DefaultFileDownload fileDownload =
            new DefaultFileDownload(CompletableFuture.completedFuture(CompletedFileDownload.builder().response(response).build()),
                                    transferProgress,
                                    this::getDownloadFileRequest,
                                    null);

        ResumableFileDownload pause = assertDoesNotThrow(() -> fileDownload.pause());

        assertThat(pause.totalSizeInBytes()).isEmpty();
    }

    @Test
    void pause_downloadRecordsPartAfterPause_shouldNotChangeToken() {
        MultipartDownloadResumeContext resumeContext = new MultipartDownloadResumeContext();
        resumeContext.addCompletedPart(1);
        resumeContext.totalParts(2);
        DownloadFileRequest request =
            DownloadFileRequest.builder()
                               .destination(file)
                               .getObjectRequest(g -> g.bucket("BUCKET").key("KEY").overrideConfiguration(
                                   o -> o.putExecutionAttribute(MULTIPART_DOWNLOAD_RESUME_CONTEXT, resumeContext)))
                               .build();
        TransferProgress transferProgress = Mockito.mock(TransferProgress.class);
        Mockito.when(transferProgress.snapshot()).thenReturn(DefaultTransferProgressSnapshot.builder()
                                                                                            .transferredBytes(1000L)
                                                                                            .build());
        DefaultFileDownload fileDownload = new DefaultFileDownload(new CompletableFuture<>(), transferProgress, () -> request,
                                                                   null);

        ResumableFileDownload pause = fileDownload.pause();
        // A part that was in flight when the download was paused can still complete.
        resumeContext.addCompletedPart(2);

        assertThat(MultipartDownloadUtils.completedParts(pause.downloadFileRequest().getObjectRequest())).containsExactly(1);
    }

    @Test
    void pause_resumedDownloadBeforeWritingToFile_shouldReturnResumedToken() throws IOException {
        File destination = destinationWithContent(1000);
        // The file was touched while the download was paused, so the token no longer matches it and resuming restarts.
        ResumableFileDownload resumedDownload =
            resumedDownloadWithCompletedParts(destination, Instant.ofEpochMilli(destination.lastModified()).minusSeconds(5));
        DefaultFileDownload fileDownload = resumedFileDownload(resumedDownload);

        ResumableFileDownload pause = fileDownload.pause();

        assertThat(pause).isSameAs(resumedDownload);
    }

    @Test
    void pause_resumedDownloadAfterWritingToFile_shouldDescribeTheFile() throws IOException {
        File destination = destinationWithContent(1000);
        ResumableFileDownload resumedDownload =
            resumedDownloadWithCompletedParts(destination, Instant.ofEpochMilli(destination.lastModified()));
        DefaultFileDownload fileDownload = resumedFileDownload(resumedDownload);
        Files.write(destination.toPath(), new byte[1500]);

        ResumableFileDownload pause = fileDownload.pause();

        assertThat(pause.bytesTransferred()).isEqualTo(1500L);
        assertThat(pause.completedParts()).isEmpty();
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

    private static DefaultFileDownload resumedFileDownload(ResumableFileDownload resumedDownload) {
        TransferProgress transferProgress = Mockito.mock(TransferProgress.class);
        Mockito.when(transferProgress.snapshot()).thenReturn(DefaultTransferProgressSnapshot.builder()
                                                                                            .transferredBytes(0L)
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

    private GetObjectResponse getObjectResponse() {
        return GetObjectResponse.builder()
                                .lastModified(Instant.now())
                                .contentLength(OBJECT_CONTENT_LENGTH)
                                .build();
    }

}