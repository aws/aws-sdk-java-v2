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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.RequestPayer;
import software.amazon.awssdk.testutils.LogCaptor;
import software.amazon.awssdk.testutils.RandomTempFile;
import software.amazon.awssdk.transfer.s3.model.ResumableFileUpload;
import software.amazon.awssdk.transfer.s3.model.UploadFileRequest;

class PauseResumeHelperTest {
    private final PauseResumeHelper helper = new PauseResumeHelper();
    private File file;

    @BeforeEach
    void setUp() throws IOException {
        file = RandomTempFile.createTempFile("test", UUID.randomUUID().toString());
        Files.write(file.toPath(), RandomStringUtils.randomAlphanumeric(1000).getBytes(StandardCharsets.UTF_8));
    }

    @AfterEach
    void tearDown() {
        file.delete();
    }

    private static Stream<Arguments> validTokens() {
        return Stream.of(
            Arguments.of("no partSizeInBytes", 1000L, null, 10L, 0L),
            Arguments.of("no totalParts", 1000L, 100L, null, 0L),
            Arguments.of("no transferredParts", 1000L, 100L, 10L, null),
            Arguments.of("part count differs from source file", 2000L, 100L, 20L, 0L),
            Arguments.of("all parts transferred", 1000L, 100L, 10L, 10L),
            Arguments.of("maximum totalParts", 1000L, 1L, 10_000L, 0L));
    }

    private static Stream<Arguments> invalidTokens() {
        return Stream.of(
            Arguments.of("zero partSizeInBytes", 0L, 10L, 0L, "partSizeInBytes"),
            Arguments.of("negative partSizeInBytes", -1L, 10L, 0L, "partSizeInBytes"),
            Arguments.of("zero partSizeInBytes without totalParts", 0L, null, 0L, "partSizeInBytes"),
            Arguments.of("zero totalParts", 100L, 0L, 0L, "totalParts"),
            Arguments.of("negative totalParts", 100L, -1L, 0L, "totalParts"),
            Arguments.of("totalParts above 10000", 100L, 10_001L, 0L, "totalParts"),
            Arguments.of("huge totalParts without partSizeInBytes", null, 2_000_000_000L, 0L, "totalParts"),
            Arguments.of("negative transferredParts", 100L, 10L, -1L, "transferredParts"),
            Arguments.of("transferredParts above totalParts", 100L, 10L, 11L, "transferredParts"),
            Arguments.of("negative transferredParts without totalParts", null, null, -1L, "transferredParts"),
            Arguments.of("transferredParts above 10000 without totalParts", 100L, null, 10_001L, "transferredParts"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validTokens")
    void validateResumeToken_validToken_doesNotThrow(String description, Long fileLength, Long partSizeInBytes,
                                                     Long totalParts, Long transferredParts) {
        ResumableFileUpload upload = upload(fileLength, partSizeInBytes, totalParts, transferredParts);
        assertThatCode(() -> helper.validateResumeToken(upload)).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidTokens")
    void validateResumeToken_invalidToken_throws(String description, Long partSizeInBytes, Long totalParts,
                                                 Long transferredParts, String invalidField) {
        ResumableFileUpload upload = upload(1000L, partSizeInBytes, totalParts, transferredParts);
        assertThatThrownBy(() -> helper.validateResumeToken(upload))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining(invalidField);
    }

    @Test
    void hasResumeToken_keyWithControlCharacters_debugLogIsOneEscapedLine() {
        UploadFileRequest uploadFileRequest =
            UploadFileRequest.builder()
                             .putObjectRequest(r -> r.bucket("bucket").key("key\r\nFORGED level=ERROR"))
                             .source(file)
                             .build();
        ResumableFileUpload upload = ResumableFileUpload.builder()
                                                        .fileLength(1000L)
                                                        .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                                        .uploadFileRequest(uploadFileRequest)
                                                        .build();
        List<String> messages;
        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            assertThat(helper.hasResumeToken(upload)).isFalse();
            messages = logCaptor.loggedEvents()
                                .stream()
                                .filter(e -> PauseResumeHelper.class.getName().equals(e.getLoggerName()))
                                .map(LogEvent::getMessage)
                                .map(m -> m.getFormattedMessage())
                                .collect(Collectors.toList());
        }

        assertThat(messages).allSatisfy(m -> assertThat(m).doesNotContain("\r", "\n"));
        assertThat(messages).anySatisfy(m -> assertThat(m).contains("with key (key\\r\\nFORGED level=ERROR)"));
    }

    @Test
    void fileModified_abortFailsForUploadIdWithControlCharacters_logsEscapedWarningAndThrowable() {
        UploadFileRequest uploadFileRequest = UploadFileRequest.builder()
                                                               .putObjectRequest(r -> r.bucket("bucket").key("key"))
                                                               .source(file)
                                                               .build();
        ResumableFileUpload upload = ResumableFileUpload.builder()
                                                        .fileLength(file.length() + 1)
                                                        .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                                        .multipartUploadId("upload\r\nFORGED")
                                                        .uploadFileRequest(uploadFileRequest)
                                                        .build();
        CompletableFuture<AbortMultipartUploadResponse> failedAbort = new CompletableFuture<>();
        failedAbort.completeExceptionally(new RuntimeException("abort\r\nfailed"));
        S3AsyncClient s3AsyncClient = mock(S3AsyncClient.class);
        when(s3AsyncClient.abortMultipartUpload(any(AbortMultipartUploadRequest.class))).thenReturn(failedAbort);

        try (LogCaptor logCaptor = LogCaptor.create(Level.WARN)) {
            assertThat(helper.fileModified(upload, s3AsyncClient)).isTrue();

            assertThat(logCaptor.loggedEvents()).anySatisfy(event -> {
                assertThat(event.getMessage().getFormattedMessage())
                    .contains("(id: upload\\r\\nFORGED)")
                    .doesNotContain("\r", "\n");
                assertThat(event.getThrown()).hasToString("java.lang.RuntimeException: abort\\r\\nfailed");
            });
        }
    }

    @Test
    void fileModified_whenFileChanged_abortCarriesRequestPayerBucketOwnerAndOverrideConfiguration() {
        PutObjectRequest putObjectRequest =
            PutObjectRequest.builder()
                            .bucket("bucket")
                            .key("key")
                            .requestPayer(RequestPayer.REQUESTER)
                            .expectedBucketOwner("111122223333")
                            .overrideConfiguration(o -> o.putHeader("x-amz-test", "value"))
                            .build();
        ResumableFileUpload upload = ResumableFileUpload.builder()
                                                        .fileLength(file.length() + 1)
                                                        .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                                        .multipartUploadId("someId")
                                                        .uploadFileRequest(r -> r.putObjectRequest(putObjectRequest).source(file))
                                                        .build();
        S3AsyncClient s3AsyncClient = mock(S3AsyncClient.class);
        when(s3AsyncClient.abortMultipartUpload(any(AbortMultipartUploadRequest.class)))
            .thenReturn(CompletableFuture.completedFuture(AbortMultipartUploadResponse.builder().build()));

        assertThat(helper.fileModified(upload, s3AsyncClient)).isTrue();

        ArgumentCaptor<AbortMultipartUploadRequest> abortCaptor = ArgumentCaptor.forClass(AbortMultipartUploadRequest.class);
        verify(s3AsyncClient).abortMultipartUpload(abortCaptor.capture());
        AbortMultipartUploadRequest abortRequest = abortCaptor.getValue();
        assertThat(abortRequest.bucket()).isEqualTo("bucket");
        assertThat(abortRequest.key()).isEqualTo("key");
        assertThat(abortRequest.uploadId()).isEqualTo("someId");
        assertThat(abortRequest.requestPayer()).isEqualTo(RequestPayer.REQUESTER);
        assertThat(abortRequest.expectedBucketOwner()).isEqualTo("111122223333");
        assertThat(abortRequest.overrideConfiguration())
            .hasValueSatisfying(o -> assertThat(o.headers()).containsEntry("x-amz-test", Collections.singletonList("value")));
    }

    private ResumableFileUpload upload(Long fileLength, Long partSizeInBytes, Long totalParts, Long transferredParts) {
        UploadFileRequest uploadFileRequest = UploadFileRequest.builder()
                                                               .putObjectRequest(r -> r.bucket("bucket").key("key"))
                                                               .source(file)
                                                               .build();
        return ResumableFileUpload.builder()
                                  .fileLength(fileLength)
                                  .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                  .partSizeInBytes(partSizeInBytes)
                                  .totalParts(totalParts)
                                  .transferredParts(transferredParts)
                                  .multipartUploadId("someId")
                                  .uploadFileRequest(uploadFileRequest)
                                  .build();
    }
}
