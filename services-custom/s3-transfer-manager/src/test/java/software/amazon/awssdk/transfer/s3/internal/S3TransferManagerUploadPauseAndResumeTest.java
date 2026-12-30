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
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute.SDK_HTTP_EXECUTION_ATTRIBUTES;
import static software.amazon.awssdk.services.s3.internal.crt.S3InternalSdkHttpExecutionAttribute.CRT_PAUSE_RESUME_TOKEN;
import static software.amazon.awssdk.services.s3.multipart.S3MultipartExecutionAttribute.RESUME_TOKEN;
import static software.amazon.awssdk.transfer.s3.SizeConstant.MB;

import com.google.common.jimfs.Jimfs;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.internal.async.FileAsyncRequestBody;
import software.amazon.awssdk.http.SdkHttpExecutionAttributes;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.internal.crt.S3CrtAsyncClient;
import software.amazon.awssdk.services.s3.internal.multipart.MultipartS3AsyncClient;
import software.amazon.awssdk.services.s3.multipart.MultipartConfiguration;
import software.amazon.awssdk.services.s3.multipart.S3ResumeToken;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.testutils.RandomTempFile;
import software.amazon.awssdk.transfer.s3.S3TransferManager;
import software.amazon.awssdk.transfer.s3.model.CompletedFileUpload;
import software.amazon.awssdk.transfer.s3.model.FileUpload;
import software.amazon.awssdk.transfer.s3.model.ResumableFileUpload;
import software.amazon.awssdk.transfer.s3.model.UploadFileRequest;
import software.amazon.awssdk.transfer.s3.util.AttributeReadHookFileSystem;

class S3TransferManagerUploadPauseAndResumeTest {
    private S3CrtAsyncClient mockS3Crt;
    private S3AsyncClient mockS3;
    private S3TransferManager tmCrt;
    private S3TransferManager tmJava;
    private S3TransferManager tmJavaMultipart;
    private UploadDirectoryHelper uploadDirectoryHelper;
    private DownloadDirectoryHelper downloadDirectoryHelper;
    private TransferManagerConfiguration configuration;
    private File file;

    @BeforeEach
    public void methodSetup() throws IOException {
        file = RandomTempFile.createTempFile("test", UUID.randomUUID().toString());
        Files.write(file.toPath(), RandomStringUtils.randomAlphanumeric(1000).getBytes(StandardCharsets.UTF_8));
        uploadDirectoryHelper = mock(UploadDirectoryHelper.class);
        configuration = mock(TransferManagerConfiguration.class);
        downloadDirectoryHelper = mock(DownloadDirectoryHelper.class);
        mockS3Crt = mock(S3CrtAsyncClient.class);
        mockS3 = mock(S3AsyncClient.class);
        tmCrt = new CrtS3TransferManager(configuration, mockS3Crt, false);
        tmJava = new GenericS3TransferManager(mockS3, uploadDirectoryHelper, configuration, downloadDirectoryHelper);
        S3AsyncClient multipartClient = MultipartS3AsyncClient.create(mockS3, MultipartConfiguration.builder().build(), true);
        tmJavaMultipart = new GenericS3TransferManager(multipartClient, uploadDirectoryHelper, configuration,
                                                       downloadDirectoryHelper);
    }

    @AfterEach
    public void methodTeardown() {
        file.delete();
        tmCrt.close();
        tmJava.close();
        tmJavaMultipart.close();
    }

    enum TmType{
        JAVA, CRT
    }

    private static Stream<Arguments> transferManagers() {
        return Stream.of(
            Arguments.of(TmType.JAVA),
            Arguments.of(TmType.CRT)
        );
    }

    private S3TransferManager configureTestBehavior(TmType tmType, PutObjectResponse response) {
        if (tmType == TmType.JAVA) {
            when(mockS3.putObject(any(PutObjectRequest.class), any(AsyncRequestBody.class)))
                .thenReturn(CompletableFuture.completedFuture(response));
            when(mockS3.abortMultipartUpload(any(AbortMultipartUploadRequest.class)))
                .thenReturn(CompletableFuture.completedFuture(AbortMultipartUploadResponse.builder().build()));
            return tmJava;
        } else {
            when(mockS3Crt.putObject(any(PutObjectRequest.class), any(Path.class)))
                .thenReturn(CompletableFuture.completedFuture(response));
            when(mockS3Crt.abortMultipartUpload(any(AbortMultipartUploadRequest.class)))
                .thenReturn(CompletableFuture.completedFuture(AbortMultipartUploadResponse.builder().build()));
            return tmCrt;
        }
    }

    @ParameterizedTest
    @MethodSource("transferManagers")
    void resumeUploadFile_noResumeToken_shouldUploadFromBeginning(TmType tmType) {
        PutObjectRequest putObjectRequest = putObjectRequest();
        PutObjectResponse response = PutObjectResponse.builder().build();
        Instant fileLastModified = Instant.ofEpochMilli(file.lastModified());
        long fileLength = file.length();

        UploadFileRequest uploadFileRequest = UploadFileRequest.builder()
                                                               .putObjectRequest(putObjectRequest)
                                                               .source(file)
                                                               .build();

        S3TransferManager tm = configureTestBehavior(tmType, response);

        CompletedFileUpload completedFileUpload = tm.resumeUploadFile(r -> r.fileLength(fileLength)
                                                                            .uploadFileRequest(uploadFileRequest)
                                                                            .fileLastModified(fileLastModified))
                                                    .completionFuture()
                                                    .join();
        assertThat(completedFileUpload.response()).isEqualTo(response);

        if (tmType == TmType.JAVA) {
            verifyActualPutObjectRequestNotResumed_tmJava();
        } else {
            verifyActualPutObjectRequestNotResumed_tmCrt();
        }
    }

    @ParameterizedTest
    @MethodSource("transferManagers")
    void resumeUploadFile_fileModified_shouldAbortExistingAndUploadFromBeginning(TmType tmType) {
        PutObjectRequest putObjectRequest = putObjectRequest();
        PutObjectResponse response = PutObjectResponse.builder().build();
        Instant fileLastModified = Instant.ofEpochMilli(file.lastModified());
        long fileLength = file.length();

        UploadFileRequest uploadFileRequest = UploadFileRequest.builder()
                                                               .putObjectRequest(putObjectRequest)
                                                               .source(file)
                                                               .build();

        S3TransferManager tm = configureTestBehavior(tmType, response);

        String multipartId = "someId";
        CompletedFileUpload completedFileUpload = tm.resumeUploadFile(r -> r.fileLength(fileLength + 10L)
                                                                            .partSizeInBytes(8 * MB)
                                                                            .totalParts(10L)
                                                                            .multipartUploadId(multipartId)
                                                                            .uploadFileRequest(uploadFileRequest)
                                                                            .fileLastModified(fileLastModified))
                                                    .completionFuture()
                                                    .join();
        assertThat(completedFileUpload.response()).isEqualTo(response);

        if (tmType == TmType.JAVA) {
            verifyActualPutObjectRequestNotResumed_tmJava();
        } else {
            verifyActualPutObjectRequestNotResumed_tmCrt();
        }

        ArgumentCaptor<AbortMultipartUploadRequest> abortMultipartUploadRequestArgumentCaptor =
            ArgumentCaptor.forClass(AbortMultipartUploadRequest.class);

        if (tmType == TmType.JAVA) {
            verify(mockS3).abortMultipartUpload(abortMultipartUploadRequestArgumentCaptor.capture());
        } else {
            verify(mockS3Crt).abortMultipartUpload(abortMultipartUploadRequestArgumentCaptor.capture());
        }

        AbortMultipartUploadRequest actualRequest = abortMultipartUploadRequestArgumentCaptor.getValue();
        assertThat(actualRequest.uploadId()).isEqualTo(multipartId);
    }

    @ParameterizedTest
    @MethodSource("transferManagers")
    void resumeUploadFile_hasValidResumeToken_shouldResumeUpload(TmType tmType) {
        PutObjectRequest putObjectRequest = putObjectRequest();
        PutObjectResponse response = PutObjectResponse.builder().build();
        Instant fileLastModified = Instant.ofEpochMilli(file.lastModified());
        long fileLength = file.length();

        UploadFileRequest uploadFileRequest = UploadFileRequest.builder()
                                                               .putObjectRequest(putObjectRequest)
                                                               .source(file)
                                                               .build();

        S3TransferManager tm = configureTestBehavior(tmType, response);

        String multipartId = "someId";
        long totalParts = 10L;
        long partSizeInBytes = 8 * MB;
        CompletedFileUpload completedFileUpload = tm.resumeUploadFile(r -> r.fileLength(fileLength)
                                                                            .partSizeInBytes(partSizeInBytes)
                                                                            .totalParts(totalParts)
                                                                            .multipartUploadId(multipartId)
                                                                            .uploadFileRequest(uploadFileRequest)
                                                                            .fileLastModified(fileLastModified))
                                                    .completionFuture()
                                                    .join();
        assertThat(completedFileUpload.response()).isEqualTo(response);

        if (tmType == TmType.JAVA) {
            verifyActualPutObjectRequestResumedAndCorrectTokenReturned_tmJava(multipartId, partSizeInBytes, totalParts);
        } else {
            verifyActualPutObjectRequestResumedAndCorrectTokenReturned_tmCrt(multipartId, partSizeInBytes, totalParts);
        }
    }

    @ParameterizedTest
    @MethodSource("transferManagers")
    void resumeUploadFile_deserializedSseCTokenWithoutKey_shouldThrowBeforeAnyS3Call(TmType tmType) {
        S3TransferManager tm = configureTestBehavior(tmType, PutObjectResponse.builder().build());
        // The file length does not match, so without the check the multipart upload would be aborted.
        ResumableFileUpload deserialized =
            ResumableFileUpload.fromString(sseCustomerResumableUpload(file.length() + 10L).serializeToString());

        assertThat(deserialized.uploadFileRequest().putObjectRequest().sseCustomerKey()).isNull();
        assertThatThrownBy(() -> tm.resumeUploadFile(deserialized))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("sseCustomerKey")
            .hasMessageNotContaining(SSE_CUSTOMER_KEY)
            .hasMessageNotContaining(SSE_CUSTOMER_KEY_MD5);

        verifyNoInteractions(mockS3, mockS3Crt);
    }

    private static Stream<Arguments> invalidResumeTokens() {
        Stream<Long[]> tokens = Stream.of(new Long[] {100L, 2_000_000_000L, 0L},
                                          new Long[] {100L, (long) Integer.MAX_VALUE + 1, 0L},
                                          new Long[] {100L, -1L, 0L},
                                          new Long[] {100L, 0L, 0L},
                                          new Long[] {100L, 10_001L, 0L},
                                          new Long[] {0L, 10L, 0L},
                                          new Long[] {-1L, 10L, 0L},
                                          new Long[] {100L, 10L, -1L},
                                          new Long[] {100L, 10L, 11L});
        return tokens.flatMap(t -> Stream.of(Arguments.of(TmType.JAVA, t[0], t[1], t[2]),
                                             Arguments.of(TmType.CRT, t[0], t[1], t[2])));
    }

    @ParameterizedTest
    @MethodSource("invalidResumeTokens")
    void resumeUploadFile_invalidResumeToken_shouldThrowWithoutCallingS3(TmType tmType, Long partSizeInBytes,
                                                                          Long totalParts, Long transferredParts) {
        Instant fileLastModified = Instant.ofEpochMilli(file.lastModified());
        long fileLength = file.length();
        UploadFileRequest uploadFileRequest = UploadFileRequest.builder()
                                                               .putObjectRequest(putObjectRequest())
                                                               .source(file)
                                                               .build();
        S3TransferManager tm = tmType == TmType.JAVA ? tmJava : tmCrt;

        assertThatThrownBy(() -> tm.resumeUploadFile(r -> r.fileLength(fileLength)
                                                           .partSizeInBytes(partSizeInBytes)
                                                           .totalParts(totalParts)
                                                           .transferredParts(transferredParts)
                                                           .multipartUploadId("someId")
                                                           .uploadFileRequest(uploadFileRequest)
                                                           .fileLastModified(fileLastModified)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Invalid resume token");

        verifyNoInteractions(mockS3, mockS3Crt);
    }

    @ParameterizedTest
    @MethodSource("transferManagers")
    void resumeUploadFile_fileModifiedWithInvalidResumeToken_shouldUploadFromBeginning(TmType tmType) {
        PutObjectResponse response = PutObjectResponse.builder().build();
        Instant fileLastModified = Instant.ofEpochMilli(file.lastModified());
        long fileLength = file.length();
        UploadFileRequest uploadFileRequest = UploadFileRequest.builder()
                                                               .putObjectRequest(putObjectRequest())
                                                               .source(file)
                                                               .build();
        S3TransferManager tm = configureTestBehavior(tmType, response);

        CompletedFileUpload completedFileUpload = tm.resumeUploadFile(r -> r.fileLength(fileLength + 10L)
                                                                            .partSizeInBytes(8 * MB)
                                                                            .totalParts(2_000_000_000L)
                                                                            .multipartUploadId("someId")
                                                                            .uploadFileRequest(uploadFileRequest)
                                                                            .fileLastModified(fileLastModified))
                                                    .completionFuture()
                                                    .join();
        assertThat(completedFileUpload.response()).isEqualTo(response);

        if (tmType == TmType.JAVA) {
            verifyActualPutObjectRequestNotResumed_tmJava();
        } else {
            verifyActualPutObjectRequestNotResumed_tmCrt();
        }
    }

    @ParameterizedTest
    @MethodSource("transferManagers")
    void resumeUploadFile_deserializedSseCTokenWithKeySupplied_shouldResumeUpload(TmType tmType) {
        PutObjectResponse response = PutObjectResponse.builder().build();
        S3TransferManager tm = configureTestBehavior(tmType, response);
        ResumableFileUpload resumable =
            ResumableFileUpload.fromString(sseCustomerResumableUpload(file.length()).serializeToString());

        ResumableFileUpload withKey = resumable.copy(b -> b.uploadFileRequest(resumable.uploadFileRequest().copy(
            r -> r.putObjectRequest(resumable.uploadFileRequest().putObjectRequest()
                                             .copy(p -> p.sseCustomerKey(SSE_CUSTOMER_KEY))))));

        CompletedFileUpload completedFileUpload = tm.resumeUploadFile(withKey).completionFuture().join();
        assertThat(completedFileUpload.response()).isEqualTo(response);

        ArgumentCaptor<PutObjectRequest> captor = ArgumentCaptor.forClass(PutObjectRequest.class);
        if (tmType == TmType.JAVA) {
            verifyActualPutObjectRequestResumedAndCorrectTokenReturned_tmJava("someId", 8 * MB, 10L);
            verify(mockS3).putObject(captor.capture(), any(AsyncRequestBody.class));
        } else {
            verifyActualPutObjectRequestResumedAndCorrectTokenReturned_tmCrt("someId", 8 * MB, 10L);
            verify(mockS3Crt).putObject(captor.capture(), any(Path.class));
        }
        assertThat(captor.getValue().sseCustomerKey()).isEqualTo(SSE_CUSTOMER_KEY);
    }

    @ParameterizedTest
    @MethodSource("transferManagers")
    void resumeUploadFile_inMemorySseCToken_shouldResumeUpload(TmType tmType) {
        PutObjectResponse response = PutObjectResponse.builder().build();
        S3TransferManager tm = configureTestBehavior(tmType, response);

        CompletedFileUpload completedFileUpload =
            tm.resumeUploadFile(sseCustomerResumableUpload(file.length())).completionFuture().join();

        assertThat(completedFileUpload.response()).isEqualTo(response);
    }

    @ParameterizedTest
    @MethodSource("transferManagers")
    void pause_whenFileChangedAfterUploadStarted_returnsTokenWithFileStateAtStart(TmType tmType) {
        Instant lastModifiedAtStart = Instant.ofEpochMilli(file.lastModified());
        long lengthAtStart = file.length();
        S3TransferManager tm = transferManagerWithUploadInProgress(tmType);

        FileUpload upload = tm.uploadFile(r -> r.putObjectRequest(putObjectRequest()).source(file));
        modifyFile();
        ResumableFileUpload resumableFileUpload = upload.pause();

        assertThat(resumableFileUpload.fileLength()).isEqualTo(lengthAtStart);
        assertThat(resumableFileUpload.fileLastModified()).isEqualTo(lastModifiedAtStart);
    }

    @ParameterizedTest
    @MethodSource("transferManagers")
    void pause_afterResume_returnsTokenWithoutPreviousResumeState(TmType tmType) {
        S3TransferManager tm = transferManagerWithUploadInProgress(tmType);

        ResumableFileUpload pausedAgain = tm.resumeUploadFile(resumableFileUpload()).pause();

        assertThat(pausedAgain.uploadFileRequest().putObjectRequest().overrideConfiguration()).isEmpty();
    }

    @Test
    void resumeUploadFile_whenFileChangesWhileRequestBodyRecordsIt_abortsAndUploadsFromBeginning() throws IOException {
        configureTestBehavior(TmType.JAVA, PutObjectResponse.builder().build());
        AtomicBoolean changed = new AtomicBoolean();
        Path source = sourceChangedWhenRequestBodyReadsIt(changed);
        // Read through NIO, like the SDK reads a file outside the default file system, so that the resume check passes.
        Instant lastModified = Instant.ofEpochMilli(Files.getLastModifiedTime(source).toMillis());

        tmJavaMultipart.resumeUploadFile(resumableFileUpload(source, Files.size(source), lastModified))
                       .completionFuture()
                       .join();

        assertThat(changed).isTrue();
        verifyActualPutObjectRequestNotResumed_tmJavaMultipart();
        verifyPreviousUploadAborted();
    }

    @Test
    void resumeUploadFile_whenSourceOnNonDefaultFileSystem_uploadsAgain() throws IOException {
        try (FileSystem fileSystem = Jimfs.newFileSystem()) {
            Path source = fileSystem.getPath("source");
            Files.write(source, RandomStringUtils.randomAlphanumeric(1000).getBytes(StandardCharsets.UTF_8));
            S3TransferManager tm = transferManagerWithUploadInProgress(TmType.JAVA);

            FileUpload upload = tm.uploadFile(r -> r.putObjectRequest(putObjectRequest()).source(source));

            assertThatCode(() -> tm.resumeUploadFile(upload.pause())).doesNotThrowAnyException();
            verify(mockS3, times(2)).putObject(any(PutObjectRequest.class), any(AsyncRequestBody.class));
        }
    }

    private S3TransferManager transferManagerWithUploadInProgress(TmType tmType) {
        if (tmType == TmType.JAVA) {
            when(mockS3.putObject(any(PutObjectRequest.class), any(AsyncRequestBody.class)))
                .thenReturn(new CompletableFuture<>());
            return tmJavaMultipart;
        }
        when(mockS3Crt.putObject(any(PutObjectRequest.class), any(Path.class))).thenReturn(new CompletableFuture<>());
        return tmCrt;
    }

    private void modifyFile() {
        long lastModified = file.lastModified();
        try {
            Files.write(file.toPath(), "more".getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        assertThat(file.setLastModified(lastModified + 10_000)).isTrue();
    }

    /**
     * Returns the test file through a file system that changes the file the first time {@link FileAsyncRequestBody} reads its
     * attributes, so that the change lands after resumeUploadFile has checked the file.
     */
    private Path sourceChangedWhenRequestBodyReadsIt(AtomicBoolean changed) {
        return AttributeReadHookFileSystem.wrap(file.toPath(), () -> {
            boolean readByRequestBody =
                Arrays.stream(new Throwable().getStackTrace())
                      .anyMatch(frame -> frame.getClassName().equals(FileAsyncRequestBody.class.getName()));
            if (readByRequestBody && changed.compareAndSet(false, true)) {
                modifyFile();
            }
        });
    }

    private ResumableFileUpload resumableFileUpload() {
        return resumableFileUpload(file.toPath(), file.length(), Instant.ofEpochMilli(file.lastModified()));
    }

    private ResumableFileUpload resumableFileUpload(Path source, long fileLength, Instant fileLastModified) {
        return ResumableFileUpload.builder()
                                  .uploadFileRequest(r -> r.putObjectRequest(putObjectRequest()).source(source))
                                  .fileLength(fileLength)
                                  .fileLastModified(fileLastModified)
                                  .partSizeInBytes(8 * MB)
                                  .totalParts(10L)
                                  .multipartUploadId("someId")
                                  .build();
    }

    private ResumableFileUpload sseCustomerResumableUpload(long fileLength) {
        PutObjectRequest putObjectRequest = putObjectRequest().copy(r -> r.sseCustomerAlgorithm("AES256")
                                                                          .sseCustomerKey(SSE_CUSTOMER_KEY)
                                                                          .sseCustomerKeyMD5(SSE_CUSTOMER_KEY_MD5));
        return ResumableFileUpload.builder()
                                  .uploadFileRequest(r -> r.putObjectRequest(putObjectRequest).source(file))
                                  .fileLength(fileLength)
                                  .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                  .partSizeInBytes(8 * MB)
                                  .totalParts(10L)
                                  .multipartUploadId("someId")
                                  .build();
    }

    private static final String SSE_CUSTOMER_KEY = "QEFCQ0RFRkdISUpLTE1OT1BRUlNUVVZXWFlaW1xdXl8=";
    private static final String SSE_CUSTOMER_KEY_MD5 = "bWQ1LW9mLXRoZS1rZXk=";

    private void verifyActualPutObjectRequestNotResumed_tmCrt() {
        ArgumentCaptor<PutObjectRequest> putObjectRequestArgumentCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);

        verify(mockS3Crt).putObject(putObjectRequestArgumentCaptor.capture(), any(Path.class));
        PutObjectRequest actualRequest = putObjectRequestArgumentCaptor.getValue();
        AwsRequestOverrideConfiguration awsRequestOverrideConfiguration = actualRequest.overrideConfiguration().get();
        SdkHttpExecutionAttributes attribute =
            awsRequestOverrideConfiguration.executionAttributes().getAttribute(SDK_HTTP_EXECUTION_ATTRIBUTES);

        assertThat(attribute.getAttribute(CRT_PAUSE_RESUME_TOKEN)).isNull();
    }

    private void verifyActualPutObjectRequestNotResumed_tmJava() {
        ArgumentCaptor<PutObjectRequest> putObjectRequestArgumentCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);

        verify(mockS3).putObject(putObjectRequestArgumentCaptor.capture(), any(AsyncRequestBody.class));
        PutObjectRequest actualRequest = putObjectRequestArgumentCaptor.getValue();

        assertThat(actualRequest.overrideConfiguration()).isEmpty();
    }

    private void verifyActualPutObjectRequestNotResumed_tmJavaMultipart() {
        ArgumentCaptor<PutObjectRequest> putObjectRequestArgumentCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);

        verify(mockS3).putObject(putObjectRequestArgumentCaptor.capture(), any(AsyncRequestBody.class));
        PutObjectRequest actualRequest = putObjectRequestArgumentCaptor.getValue();

        assertThat(actualRequest.overrideConfiguration().map(c -> c.executionAttributes().getAttribute(RESUME_TOKEN))).isEmpty();
    }

    private void verifyPreviousUploadAborted() {
        ArgumentCaptor<AbortMultipartUploadRequest> abortCaptor = ArgumentCaptor.forClass(AbortMultipartUploadRequest.class);
        verify(mockS3).abortMultipartUpload(abortCaptor.capture());
        assertThat(abortCaptor.getValue().uploadId()).isEqualTo("someId");
    }

    private void verifyActualPutObjectRequestResumedAndCorrectTokenReturned_tmJava(String multipartId, long partSizeInBytes,
                                                                                   long totalParts) {
        ArgumentCaptor<PutObjectRequest> putObjectRequestArgumentCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);

        verify(mockS3).putObject(putObjectRequestArgumentCaptor.capture(), any(AsyncRequestBody.class));
        PutObjectRequest actualRequest = putObjectRequestArgumentCaptor.getValue();
        AwsRequestOverrideConfiguration awsRequestOverrideConfiguration = actualRequest.overrideConfiguration().get();

        assertThat(awsRequestOverrideConfiguration.executionAttributes().getAttribute(RESUME_TOKEN)).isNotNull();
        S3ResumeToken s3ResumeToken = awsRequestOverrideConfiguration.executionAttributes().getAttribute(RESUME_TOKEN);

        assertThat(s3ResumeToken.uploadId()).isEqualTo(multipartId);
        assertThat(s3ResumeToken.partSize()).isEqualTo(partSizeInBytes);
        assertThat(s3ResumeToken.totalNumParts()).isEqualTo(totalParts);
        assertThat(s3ResumeToken.numPartsCompleted()).isEqualTo(0L);
    }

    private void verifyActualPutObjectRequestResumedAndCorrectTokenReturned_tmCrt(String multipartId, long partSizeInBytes,
                                                                                  long totalParts) {
        ArgumentCaptor<PutObjectRequest> putObjectRequestArgumentCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);

        verify(mockS3Crt).putObject(putObjectRequestArgumentCaptor.capture(), any(Path.class));
        PutObjectRequest actualRequest = putObjectRequestArgumentCaptor.getValue();
        AwsRequestOverrideConfiguration awsRequestOverrideConfiguration = actualRequest.overrideConfiguration().get();
        SdkHttpExecutionAttributes attribute =
            awsRequestOverrideConfiguration.executionAttributes().getAttribute(SDK_HTTP_EXECUTION_ATTRIBUTES);

        assertThat(attribute.getAttribute(CRT_PAUSE_RESUME_TOKEN)).satisfies(token -> {
            assertThat(token.getUploadId()).isEqualTo(multipartId);
            assertThat(token.getPartSize()).isEqualTo(partSizeInBytes);
            assertThat(token.getTotalNumParts()).isEqualTo(totalParts);
            assertThat(token.getNumPartsCompleted()).isEqualTo(0L);
        });
    }

    private static PutObjectRequest putObjectRequest() {
        return PutObjectRequest.builder()
                               .key("key")
                               .bucket("bucket")
                               .build();
    }

}
