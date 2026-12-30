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

package software.amazon.awssdk.transfer.s3.util;


import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.services.s3.multipart.S3MultipartExecutionAttribute.MULTIPART_DOWNLOAD_RESUME_CONTEXT;
import static software.amazon.awssdk.transfer.s3.internal.utils.ResumableRequestConverter.completedDownloadResponse;
import static software.amazon.awssdk.transfer.s3.internal.utils.ResumableRequestConverter.hasUnresumableRange;
import static software.amazon.awssdk.transfer.s3.internal.utils.ResumableRequestConverter.isDownloadComplete;
import static software.amazon.awssdk.transfer.s3.internal.utils.ResumableRequestConverter.toCrtDownloadFileRequest;
import static software.amazon.awssdk.transfer.s3.internal.utils.ResumableRequestConverter.toDownloadFileRequestAndTransformer;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import io.reactivex.Flowable;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.awscore.DefaultAwsResponseMetadata;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.core.async.SdkPublisher;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.services.s3.internal.multipart.MultipartDownloadResumeContext;
import software.amazon.awssdk.services.s3.internal.multipart.MultipartDownloadUtils;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.S3ResponseMetadata;
import software.amazon.awssdk.services.s3.model.StorageClass;
import software.amazon.awssdk.testutils.LogCaptor;
import software.amazon.awssdk.testutils.RandomTempFile;
import software.amazon.awssdk.transfer.s3.model.DownloadFileRequest;
import software.amazon.awssdk.transfer.s3.model.ResumableFileDownload;
import software.amazon.awssdk.utils.Pair;

class ResumableRequestConverterTest {
    private static final String ETAG_FOO = "acbd18db4cc2f85cedef654fccc4a4d8";
    private static final String ETAG_BAR = "37b51d194a7513e45b56f6524f2d51f2";
    private static final String ETAG_BAR_UPPERCASE = "ddc35f88fa71b6ef142ae61f35364653";
    private static final Instant S3_LAST_MODIFIED = Instant.parse("2026-09-28T12:00:00Z");

    private File file;

    @BeforeEach
    public void methodSetup() throws IOException {
        file = RandomTempFile.createTempFile("test", UUID.randomUUID().toString());
        Files.write(file.toPath(), RandomStringUtils.randomAlphanumeric(1000).getBytes(StandardCharsets.UTF_8));
    }

    @AfterEach
    public void methodTeardown() {
        file.delete();
    }

    @Test
    void toDownloadFileAndTransformer_notModified_shouldSetRangeAccordingly() {
        Instant s3ObjectLastModified = Instant.now();
        GetObjectRequest getObjectRequest = getObjectRequest();
        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest)
                                                                     .destination(file)
                                                                     .build();
        Instant fileLastModified = Instant.ofEpochMilli(file.lastModified());
        ResumableFileDownload resumableFileDownload = ResumableFileDownload.builder()
                                                                           .bytesTransferred(file.length())
                                                                           .s3ObjectLastModified(s3ObjectLastModified)
                                                                           .fileLastModified(fileLastModified)
                                                                           .downloadFileRequest(downloadFileRequest)
                                                                           .build();
        Pair<DownloadFileRequest, AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>> actual =
            toDownloadFileRequestAndTransformer(resumableFileDownload, headObjectResponse(s3ObjectLastModified),
                                                downloadFileRequest);
        verifyActualGetObjectRequest(getObjectRequest, actual.left().getObjectRequest(), "bytes=1000-2000");
    }

    @Test
    void toDownloadFileAndTransformer_s3ObjectModified_shouldStartFromBeginning() {
        Instant s3ObjectLastModified = Instant.now().minusSeconds(5);
        GetObjectRequest getObjectRequest = getObjectRequest();
        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest)
                                                                     .destination(file)
                                                                     .build();
        Instant fileLastModified = Instant.ofEpochMilli(file.lastModified());
        ResumableFileDownload resumableFileDownload = ResumableFileDownload.builder()
                                                                           .bytesTransferred(1000L)
                                                                           .s3ObjectLastModified(s3ObjectLastModified)
                                                                           .fileLastModified(fileLastModified)
                                                                           .downloadFileRequest(downloadFileRequest)
                                                                           .build();
        Pair<DownloadFileRequest, AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>> actual =
            toDownloadFileRequestAndTransformer(resumableFileDownload, headObjectResponse(Instant.now()),
                                                downloadFileRequest);
        verifyActualGetObjectRequest(getObjectRequest, actual.left().getObjectRequest(), null);
    }

    @Test
    void toDownloadFileAndTransformer_fileLastModifiedTimeChanged_shouldStartFromBeginning() throws IOException {
        Instant s3ObjectLastModified = Instant.now();
        GetObjectRequest getObjectRequest = getObjectRequest();
        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest)
                                                                     .destination(file)
                                                                     .build();
        Instant fileLastModified = Instant.now().minusSeconds(10);
        ResumableFileDownload resumableFileDownload = ResumableFileDownload.builder()
                                                                           .bytesTransferred(1000L)
                                                                           .s3ObjectLastModified(s3ObjectLastModified)
                                                                           .fileLastModified(fileLastModified)
                                                                           .downloadFileRequest(downloadFileRequest)
                                                                           .build();
        Pair<DownloadFileRequest, AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>> actual =
            toDownloadFileRequestAndTransformer(resumableFileDownload, headObjectResponse(s3ObjectLastModified),
                                                downloadFileRequest);
        verifyActualGetObjectRequest(getObjectRequest, actual.left().getObjectRequest(), null);
    }

    static Stream<Arguments> EtagTestCases() {
        return Stream.of(
            Arguments.of(ETAG_FOO, null),
            Arguments.of(ETAG_BAR, "bytes=1000-2000"),
            Arguments.of(null, "bytes=1000-2000"),
            Arguments.of(ETAG_BAR_UPPERCASE, null)
        );
    }

    @ParameterizedTest
    @MethodSource("EtagTestCases")
    void toDownloadFileAndTransformer_fileEtagChanged_shouldRestartOrResume(String etag, String range) {
        Instant s3ObjectLastModified = Instant.now();
        GetObjectRequest getObjectRequest = getObjectRequest();
        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest)
                                                                     .destination(file)
                                                                     .build();

        ResumableFileDownload resumableFileDownload = ResumableFileDownload.builder()
                                                                           .bytesTransferred(1000L)
                                                                           .s3ObjectLastModified(s3ObjectLastModified)
                                                                           .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                                                           .s3ObjectEtag(etag)
                                                                           .downloadFileRequest(downloadFileRequest)
                                                                           .build();
        Pair<DownloadFileRequest, AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>> actual =
            toDownloadFileRequestAndTransformer(resumableFileDownload, headObjectResponse(s3ObjectLastModified),
                                                downloadFileRequest);
        verifyActualGetObjectRequest(getObjectRequest, actual.left().getObjectRequest(), range);
    }

    @Test
    void toDownloadFileAndTransformer_fileEtagChanged_shouldLogHint() {
        Instant s3ObjectLastModified = Instant.now();
        GetObjectRequest getObjectRequest = getObjectRequest();
        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest)
                                                                     .destination(file)
                                                                     .build();

        ResumableFileDownload resumableFileDownload = ResumableFileDownload.builder()
                                                                           .bytesTransferred(1000L)
                                                                           .s3ObjectLastModified(s3ObjectLastModified)
                                                                           .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                                                           .s3ObjectEtag("acbd18db4cc2f85cedef654fccc4a4d8")
                                                                           .downloadFileRequest(downloadFileRequest)
                                                                           .build();
        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
                toDownloadFileRequestAndTransformer(resumableFileDownload, headObjectResponse(s3ObjectLastModified),
                                                    downloadFileRequest);
            List<LogEvent> logEvents = logCaptor.loggedEvents();

            assertThat(logEvents.get(0).getMessage().getFormattedMessage())
                .contains("The ETag of the requested object in bucket (bucket) with key (key)"
                          + " has changed since the last pause. The SDK will download the S3 object from the beginning");
        }
    }

    @Test
    void toDownloadFileAndTransformer_s3ObjectModifiedKeyWithControlCharacters_debugLogIsOneEscapedLine() {
        GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                                                            .bucket("bucket")
                                                            .key("key\r\nFORGED level=ERROR")
                                                            .build();
        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest)
                                                                     .destination(file)
                                                                     .build();
        ResumableFileDownload resumableFileDownload =
            ResumableFileDownload.builder()
                                 .bytesTransferred(1000L)
                                 .s3ObjectLastModified(Instant.now().minusSeconds(5))
                                 .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                 .downloadFileRequest(downloadFileRequest)
                                 .build();
        List<String> messages;
        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            toDownloadFileRequestAndTransformer(resumableFileDownload, headObjectResponse(Instant.now()),
                                                downloadFileRequest);
            messages = logCaptor.loggedEvents()
                                .stream()
                                .map(e -> e.getMessage().getFormattedMessage())
                                .collect(Collectors.toList());
        }

        assertThat(messages).allSatisfy(m -> assertThat(m).doesNotContain("\r", "\n"));
        assertThat(messages).anySatisfy(m -> assertThat(m).contains(
            "The requested object in bucket (bucket) with key (key\\r\\nFORGED level=ERROR) has been modified"));
    }

    @ParameterizedTest
    @CsvSource({", none", "bytes=0-999, bytes=0-999"})
    void toDownloadFileAndTransformer_noByteRemains_shouldLogRestart(String range, String loggedRange) {
        Instant s3ObjectLastModified = Instant.now();
        DownloadFileRequest downloadFileRequest =
            DownloadFileRequest.builder()
                               .getObjectRequest(getObjectRequest().copy(g -> g.range(range)))
                               .destination(file)
                               .build();
        ResumableFileDownload resumableFileDownload =
            ResumableFileDownload.builder()
                                 .bytesTransferred(file.length())
                                 .s3ObjectLastModified(s3ObjectLastModified)
                                 .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                 .downloadFileRequest(downloadFileRequest)
                                 .build();
        HeadObjectResponse shorterObject = headObjectResponse(s3ObjectLastModified).copy(r -> r.contentLength(file.length() - 1));

        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            toDownloadFileRequestAndTransformer(resumableFileDownload, shorterObject, downloadFileRequest);

            assertThat(logCaptor.loggedEvents()).anySatisfy(e -> assertThat(e.getMessage().getFormattedMessage()).isEqualTo(
                "Could not compute a range for the remaining bytes [originalRange=" + loggedRange + ", bytesTransferred="
                + file.length() + "]. The SDK will re-download the object from the beginning."));
        }
    }

    @Test
    void toDownloadFileAndTransformer_fileLengthChanged_shouldStartFromBeginning() {
        Instant s3ObjectLastModified = Instant.now();
        GetObjectRequest getObjectRequest = getObjectRequest();
        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest)
                                                                     .destination(file)
                                                                     .build();
        Instant fileLastModified = Instant.now().minusSeconds(10);
        ResumableFileDownload resumableFileDownload = ResumableFileDownload.builder()
                                                                           .bytesTransferred(1100L)
                                                                           .s3ObjectLastModified(s3ObjectLastModified)
                                                                           .fileLastModified(fileLastModified)
                                                                           .downloadFileRequest(downloadFileRequest)
                                                                           .build();
        Pair<DownloadFileRequest, AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>> actual =
            toDownloadFileRequestAndTransformer(resumableFileDownload, headObjectResponse(s3ObjectLastModified),
                                                downloadFileRequest);
        verifyActualGetObjectRequest(getObjectRequest, actual.left().getObjectRequest(), null);
    }

    @Test
    void toDownloadFileAndTransformer_partNumberSet_shouldRestartFromBeginning() {
        Instant s3ObjectLastModified = Instant.now();
        GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                                                            .bucket("bucket")
                                                            .key("key")
                                                            .partNumber(3)
                                                            .build();
        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest)
                                                                     .destination(file)
                                                                     .build();
        Instant fileLastModified = Instant.ofEpochMilli(file.lastModified());
        ResumableFileDownload resumableFileDownload = ResumableFileDownload.builder()
                                                                           .bytesTransferred(file.length())
                                                                           .s3ObjectLastModified(s3ObjectLastModified)
                                                                           .fileLastModified(fileLastModified)
                                                                           .downloadFileRequest(downloadFileRequest)
                                                                           .build();
        Pair<DownloadFileRequest, AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>> actual =
            toDownloadFileRequestAndTransformer(resumableFileDownload, headObjectResponse(s3ObjectLastModified),
                                                downloadFileRequest);
        GetObjectRequest actualRequest = actual.left().getObjectRequest();
        verifyActualGetObjectRequest(getObjectRequest, actualRequest, null);
        assertThat(actualRequest.partNumber()).isEqualTo(3);
        assertThat(actualRequest.ifUnmodifiedSince()).isEqualTo(s3ObjectLastModified);
    }

    @Test
    void toDownloadFileAndTransformer_partNumberSet_shouldUseCreateOrReplace() throws Exception {
        Instant s3ObjectLastModified = Instant.now();
        // Simulate a partial download: 500 bytes already on disk from a 1000-byte part
        byte[] partialContent = RandomStringUtils.randomAlphanumeric(500).getBytes(StandardCharsets.UTF_8);
        byte[] fullPartContent = RandomStringUtils.randomAlphanumeric(1000).getBytes(StandardCharsets.UTF_8);
        Files.write(file.toPath(), partialContent);

        GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                                                            .bucket("bucket")
                                                            .key("key")
                                                            .partNumber(3)
                                                            .build();
        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .getObjectRequest(getObjectRequest)
                                                                     .destination(file)
                                                                     .build();
        Instant fileLastModified = Instant.ofEpochMilli(file.lastModified());
        ResumableFileDownload resumableFileDownload = ResumableFileDownload.builder()
                                                                           .bytesTransferred((long) partialContent.length)
                                                                           .s3ObjectLastModified(s3ObjectLastModified)
                                                                           .fileLastModified(fileLastModified)
                                                                           .downloadFileRequest(downloadFileRequest)
                                                                           .build();

        Pair<DownloadFileRequest, AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>> actual =
            toDownloadFileRequestAndTransformer(resumableFileDownload, headObjectResponse(s3ObjectLastModified),
                                                downloadFileRequest);

        AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> transformer = actual.right();
        CompletableFuture<GetObjectResponse> future = transformer.prepare();
        transformer.onResponse(GetObjectResponse.builder().build());
        transformer.onStream(SdkPublisher.adapt(Flowable.just(ByteBuffer.wrap(fullPartContent))));
        future.get(5, TimeUnit.SECONDS);

        assertThat(file.length()).isEqualTo(fullPartContent.length);
        assertThat(file).hasBinaryContent(fullPartContent);
    }

    static Stream<Arguments> resumeCases() {
        return Stream.of(
            Arguments.of("remaining parts", getObjectRequestWithCompletedFirstPart(), null),
            Arguments.of("remaining parts, user If-Match", getObjectRequestWithCompletedFirstPart().toBuilder()
                                                                                                   .ifMatch("*")
                                                                                                   .build(), null),
            Arguments.of("range", getObjectRequest(), "bytes=1000-2000"),
            Arguments.of("range, user If-Match", getObjectRequest().toBuilder().ifMatch("*").build(), "bytes=1000-2000")
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("resumeCases")
    void toDownloadFileAndTransformer_resume_shouldSetIfMatchToResumedETag(String description,
                                                                          GetObjectRequest getObjectRequest,
                                                                          String expectedRange) {
        DownloadFileRequest downloadFileRequest = downloadFileRequest(getObjectRequest);

        GetObjectRequest actualRequest =
            toDownloadFileRequestAndTransformer(resumableFileDownload(downloadFileRequest, S3_LAST_MODIFIED, ETAG_BAR),
                                                headObjectResponse(S3_LAST_MODIFIED), downloadFileRequest)
                .left().getObjectRequest();

        assertThat(actualRequest.ifMatch()).isEqualTo(ETAG_BAR);
        assertThat(actualRequest.range()).isEqualTo(expectedRange);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("resumeCases")
    void toDownloadFileAndTransformer_resumeWithoutETag_shouldNotChangeIfMatch(String description,
                                                                              GetObjectRequest getObjectRequest,
                                                                              String expectedRange) {
        DownloadFileRequest downloadFileRequest = downloadFileRequest(getObjectRequest);

        GetObjectRequest actualRequest =
            toDownloadFileRequestAndTransformer(resumableFileDownload(downloadFileRequest, S3_LAST_MODIFIED, null),
                                                headObjectResponse(S3_LAST_MODIFIED), downloadFileRequest)
                .left().getObjectRequest();

        assertThat(actualRequest.ifMatch()).isEqualTo(getObjectRequest.ifMatch());
    }

    @Test
    void toDownloadFileAndTransformer_remainingParts_shouldKeepResumeContext() {
        GetObjectRequest getObjectRequest = getObjectRequestWithCompletedFirstPart();
        DownloadFileRequest downloadFileRequest = downloadFileRequest(getObjectRequest);

        GetObjectRequest actualRequest =
            toDownloadFileRequestAndTransformer(resumableFileDownload(downloadFileRequest, S3_LAST_MODIFIED, ETAG_BAR),
                                                headObjectResponse(S3_LAST_MODIFIED), downloadFileRequest)
                .left().getObjectRequest();

        assertThat(MultipartDownloadUtils.multipartDownloadResumeContext(actualRequest))
            .containsSame(MultipartDownloadUtils.multipartDownloadResumeContext(getObjectRequest).get());
    }

    static Stream<Arguments> restartCases() {
        return Stream.of(
            Arguments.of("S3 object last modified changed", getObjectRequestWithCompletedFirstPart(),
                         S3_LAST_MODIFIED.minusSeconds(5), ETAG_BAR, false),
            Arguments.of("S3 object ETag changed", getObjectRequestWithCompletedFirstPart(),
                         S3_LAST_MODIFIED, ETAG_FOO, false),
            Arguments.of("local file modified", getObjectRequestWithCompletedFirstPart(),
                         S3_LAST_MODIFIED, ETAG_BAR, true),
            Arguments.of("partNumber set", getObjectRequestWithCompletedFirstPart().toBuilder().partNumber(3).build(),
                         S3_LAST_MODIFIED, ETAG_BAR, false),
            Arguments.of("unresumable range", getObjectRequestWithResumeContext(new MultipartDownloadResumeContext())
                                                  .toBuilder().range("bytes=0-99").build(),
                         S3_LAST_MODIFIED, ETAG_BAR, false)
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("restartCases")
    void toDownloadFileAndTransformer_restart_shouldUseNewResumeContext(String description,
                                                                       GetObjectRequest getObjectRequest,
                                                                       Instant s3ObjectLastModified,
                                                                       String s3ObjectEtag,
                                                                       boolean fileModified) {
        DownloadFileRequest downloadFileRequest = downloadFileRequest(getObjectRequest);
        ResumableFileDownload resumableFileDownload =
            resumableFileDownload(downloadFileRequest, s3ObjectLastModified, s3ObjectEtag)
                .copy(b -> b.fileLastModified(fileModified ? Instant.now().minusSeconds(10)
                                                           : Instant.ofEpochMilli(file.lastModified())));

        GetObjectRequest actualRequest =
            toDownloadFileRequestAndTransformer(resumableFileDownload, headObjectResponse(S3_LAST_MODIFIED), downloadFileRequest)
                .left().getObjectRequest();

        MultipartDownloadResumeContext originalContext =
            MultipartDownloadUtils.multipartDownloadResumeContext(getObjectRequest).get();
        assertThat(MultipartDownloadUtils.multipartDownloadResumeContext(actualRequest))
            .hasValueSatisfying(ctx -> assertThat(ctx).isNotSameAs(originalContext)
                                                      .satisfies(c -> assertThat(c.completedParts()).isEmpty()));
        assertThat(actualRequest.ifMatch()).isNull();
        assertThat(actualRequest.ifUnmodifiedSince()).isEqualTo(S3_LAST_MODIFIED);
    }

    static Stream<Arguments> unresumableRangeCases() {
        return Stream.of(Arguments.of(null, 0L, 0L, true),
                         Arguments.of(null, 1000L, 2000L, false),
                         Arguments.of(null, 2000L, 2000L, true),
                         Arguments.of(null, 2100L, 2000L, true),
                         Arguments.of("bytes=0-1999", 1000L, 2000L, false),
                         Arguments.of("bytes=0-999", 1000L, 2000L, true),
                         Arguments.of("bytes=1000-9999", 1000L, 2000L, true),
                         Arguments.of("bytes=0-1,5-6", 0L, 2000L, true));
    }

    @ParameterizedTest(name = "range={0}, bytesTransferred={1}, contentLength={2}")
    @MethodSource("unresumableRangeCases")
    void hasUnresumableRange_shouldBeTrueOnlyForUnparsableOrFullyDownloadedRange(String range,
                                                                                long bytesTransferred,
                                                                                long contentLength,
                                                                                boolean expected) {
        DownloadFileRequest downloadFileRequest = downloadFileRequest(getObjectRequest().toBuilder().range(range).build());

        assertThat(hasUnresumableRange(downloadFileRequest, bytesTransferred, contentLength)).isEqualTo(expected);
    }

    static Stream<Arguments> fullLengthFileCases() {
        return Stream.of(
            Arguments.of("object unchanged", getObjectRequest(), S3_LAST_MODIFIED, true),
            Arguments.of("object changed", getObjectRequest(), S3_LAST_MODIFIED.minusSeconds(5), false),
            Arguments.of("partNumber set", getObjectRequest().copy(r -> r.partNumber(1)), S3_LAST_MODIFIED, false),
            Arguments.of("multiple ranges", getObjectRequest().copy(r -> r.range("bytes=0-1,5-6")), S3_LAST_MODIFIED, false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fullLengthFileCases")
    void isDownloadComplete_fullLengthFile_shouldBeTrueOnlyForUnchangedObject(String description,
                                                                             GetObjectRequest getObjectRequest,
                                                                             Instant s3ObjectLastModified,
                                                                             boolean expected) {
        ResumableFileDownload token = resumableFileDownload(downloadFileRequest(getObjectRequest), s3ObjectLastModified,
                                                            ETAG_BAR);
        HeadObjectResponse headObjectResponse =
            headObjectResponse(S3_LAST_MODIFIED).copy(r -> r.contentLength(file.length()));

        assertThat(isDownloadComplete(token, headObjectResponse)).isEqualTo(expected);
    }

    @Test
    void isDownloadComplete_emptyObjectWithoutDestinationFile_shouldBeFalse() {
        file.delete();
        ResumableFileDownload token = resumableFileDownload(downloadFileRequest(getObjectRequest()), S3_LAST_MODIFIED, ETAG_BAR);
        HeadObjectResponse headObjectResponse = headObjectResponse(S3_LAST_MODIFIED).copy(r -> r.contentLength(0L));

        assertThat(isDownloadComplete(token, headObjectResponse)).isFalse();
    }

    @Test
    void isDownloadComplete_objectChanged_shouldNotLog() {
        ResumableFileDownload token = resumableFileDownload(downloadFileRequest(getObjectRequest()),
                                                            S3_LAST_MODIFIED.minusSeconds(5), ETAG_BAR);
        HeadObjectResponse headObjectResponse = headObjectResponse(S3_LAST_MODIFIED).copy(r -> r.contentLength(file.length()));

        try (LogCaptor logCaptor = LogCaptor.create(Level.DEBUG)) {
            assertThat(isDownloadComplete(token, headObjectResponse)).isFalse();
            assertThat(logCaptor.loggedEvents())
                .noneMatch(e -> e.getMessage().getFormattedMessage().contains("from the beginning"));
        }
    }

    @Test
    void completedDownloadResponse_withoutRange_shouldCopyHeadObjectResponse() {
        S3ResponseMetadata responseMetadata =
            S3ResponseMetadata.create(DefaultAwsResponseMetadata.create(Collections.emptyMap()));
        SdkHttpResponse httpResponse = SdkHttpResponse.builder().statusCode(200).build();
        HeadObjectResponse.Builder headObjectResponse = HeadObjectResponse.builder()
                                                                          .contentLength(file.length())
                                                                          .lastModified(S3_LAST_MODIFIED)
                                                                          .eTag(ETAG_BAR)
                                                                          .partsCount(2)
                                                                          .bucketKeyEnabled(true)
                                                                          .storageClass(StorageClass.GLACIER)
                                                                          .metadata(Collections.singletonMap("key", "value"));
        headObjectResponse.responseMetadata(responseMetadata).sdkHttpResponse(httpResponse);
        GetObjectResponse.Builder expected = GetObjectResponse.builder()
                                                              .contentLength(file.length())
                                                              .lastModified(S3_LAST_MODIFIED)
                                                              .eTag(ETAG_BAR)
                                                              .partsCount(2)
                                                              .bucketKeyEnabled(true)
                                                              .storageClass(StorageClass.GLACIER)
                                                              .metadata(Collections.singletonMap("key", "value"));
        expected.responseMetadata(responseMetadata).sdkHttpResponse(httpResponse);
        ResumableFileDownload token = resumableFileDownload(downloadFileRequest(getObjectRequest()), S3_LAST_MODIFIED, ETAG_BAR);

        assertThat(completedDownloadResponse(token, headObjectResponse.build())).isEqualTo(expected.build());
    }

    @Test
    void toDownloadFileAndTransformer_completedPartsWithoutResumeContext_shouldRestart() {
        DownloadFileRequest downloadFileRequest = downloadFileRequest(getObjectRequest());

        GetObjectRequest actualRequest =
            toDownloadFileRequestAndTransformer(resumableFileDownloadWithCompletedParts(downloadFileRequest,
                                                                                        Arrays.asList(1, 3)),
                                                headObjectResponse(S3_LAST_MODIFIED), downloadFileRequest)
                .left().getObjectRequest();

        assertThat(actualRequest.range()).isNull();
        assertThat(actualRequest.ifMatch()).isNull();
        assertThat(actualRequest.ifUnmodifiedSince()).isEqualTo(S3_LAST_MODIFIED);
        assertThat(MultipartDownloadUtils.multipartDownloadResumeContext(actualRequest))
            .hasValueSatisfying(ctx -> assertThat(ctx.completedParts()).isEmpty());
    }

    @Test
    void toDownloadFileAndTransformer_completedPartsWithEmptyResumeContext_shouldRestart() {
        MultipartDownloadResumeContext emptyContext = new MultipartDownloadResumeContext();
        DownloadFileRequest downloadFileRequest = downloadFileRequest(getObjectRequestWithResumeContext(emptyContext));

        GetObjectRequest actualRequest =
            toDownloadFileRequestAndTransformer(resumableFileDownloadWithCompletedParts(downloadFileRequest,
                                                                                        Arrays.asList(1, 3)),
                                                headObjectResponse(S3_LAST_MODIFIED), downloadFileRequest)
                .left().getObjectRequest();

        assertThat(actualRequest.range()).isNull();
        assertThat(actualRequest.ifMatch()).isNull();
        assertThat(MultipartDownloadUtils.multipartDownloadResumeContext(actualRequest))
            .hasValueSatisfying(ctx -> assertThat(ctx).isNotSameAs(emptyContext)
                                                      .satisfies(c -> assertThat(c.completedParts()).isEmpty()));
    }

    @Test
    void toDownloadFileAndTransformer_completedPartsWithResumeContext_shouldResumeRemainingParts() {
        GetObjectRequest getObjectRequest = getObjectRequestWithCompletedFirstPart();
        DownloadFileRequest downloadFileRequest = downloadFileRequest(getObjectRequest);

        GetObjectRequest actualRequest =
            toDownloadFileRequestAndTransformer(resumableFileDownloadWithCompletedParts(downloadFileRequest,
                                                                                        Collections.singletonList(1)),
                                                headObjectResponse(S3_LAST_MODIFIED), downloadFileRequest)
                .left().getObjectRequest();

        assertThat(actualRequest.range()).isNull();
        assertThat(actualRequest.ifMatch()).isEqualTo(ETAG_BAR);
        assertThat(MultipartDownloadUtils.multipartDownloadResumeContext(actualRequest))
            .containsSame(MultipartDownloadUtils.multipartDownloadResumeContext(getObjectRequest).get());
    }

    @Test
    void toDownloadFileAndTransformer_noCompletedPartsWithoutResumeContext_shouldResumeByRange() {
        DownloadFileRequest downloadFileRequest = downloadFileRequest(getObjectRequest());

        GetObjectRequest actualRequest =
            toDownloadFileRequestAndTransformer(resumableFileDownloadWithCompletedParts(downloadFileRequest,
                                                                                        Collections.emptyList()),
                                                headObjectResponse(S3_LAST_MODIFIED), downloadFileRequest)
                .left().getObjectRequest();

        assertThat(actualRequest.range()).isEqualTo("bytes=1000-2000");
        assertThat(actualRequest.ifMatch()).isEqualTo(ETAG_BAR);
        assertThat(MultipartDownloadUtils.multipartDownloadResumeContext(actualRequest)).isEmpty();
    }

    @Test
    void toDownloadFileAndTransformer_completedPartsWithoutResumeContext_shouldReplaceFile() throws Exception {
        byte[] objectContent = RandomStringUtils.randomAlphanumeric(500).getBytes(StandardCharsets.UTF_8);
        DownloadFileRequest downloadFileRequest = downloadFileRequest(getObjectRequest());
        AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> transformer =
            toDownloadFileRequestAndTransformer(resumableFileDownloadWithCompletedParts(downloadFileRequest,
                                                                                        Arrays.asList(1, 3)),
                                                headObjectResponse(S3_LAST_MODIFIED), downloadFileRequest)
                .right();
        CompletableFuture<GetObjectResponse> future = transformer.prepare();
        transformer.onResponse(GetObjectResponse.builder().build());
        transformer.onStream(SdkPublisher.adapt(Flowable.just(ByteBuffer.wrap(objectContent))));
        future.get(5, TimeUnit.SECONDS);

        assertThat(file).hasBinaryContent(objectContent);
    }

    static Stream<Arguments> rangeResumeWriteCases() {
        return Stream.of(
            Arguments.of("no user range", null, 0, 2000),
            Arguments.of("user range", "bytes=500-1499", 500, 1500)
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rangeResumeWriteCases")
    void toDownloadFileAndTransformer_rangeResume_shouldWriteAtBytesTransferred(
        String description, String range, int rangeStart, int rangeEndExclusive) throws Exception {
        byte[] object = RandomStringUtils.randomAlphanumeric(2000).getBytes(StandardCharsets.UTF_8);
        int resumeOffset = rangeStart + 400;
        Files.write(file.toPath(), Arrays.copyOfRange(object, rangeStart, resumeOffset));
        byte[] trailingBytes = Arrays.copyOfRange(object, resumeOffset, resumeOffset + 100);
        AtomicBoolean appended = new AtomicBoolean();
        Runnable appendTrailingBytes = () -> {
            if (appended.compareAndSet(false, true)) {
                append(trailingBytes);
            }
        };
        Path destination = AttributeReadHookFileSystem.wrap(file.toPath(), appendTrailingBytes);
        DownloadFileRequest downloadFileRequest =
            DownloadFileRequest.builder()
                               .getObjectRequest(getObjectRequest().toBuilder().range(range).build())
                               .destination(destination)
                               .build();
        ResumableFileDownload resumableFileDownload = resumableFileDownload(downloadFileRequest, S3_LAST_MODIFIED, ETAG_BAR);

        AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> transformer =
            toDownloadFileRequestAndTransformer(resumableFileDownload, headObjectResponse(S3_LAST_MODIFIED),
                                                downloadFileRequest)
                .right();
        appendTrailingBytes.run();
        stream(transformer, Arrays.copyOfRange(object, resumeOffset, rangeEndExclusive));

        assertThat(file).hasBinaryContent(Arrays.copyOfRange(object, rangeStart, rangeEndExclusive));
    }

    @Test
    void toDownloadFileAndTransformer_rangeResumeWithNothingTransferred_shouldCreateFile() throws Exception {
        byte[] object = RandomStringUtils.randomAlphanumeric(2000).getBytes(StandardCharsets.UTF_8);
        Files.delete(file.toPath());
        DownloadFileRequest downloadFileRequest = downloadFileRequest(getObjectRequest());

        Pair<DownloadFileRequest, AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>> actual =
            toDownloadFileRequestAndTransformer(resumableFileDownload(downloadFileRequest, S3_LAST_MODIFIED, ETAG_BAR),
                                                headObjectResponse(S3_LAST_MODIFIED), downloadFileRequest);
        stream(actual.right(), object);

        assertThat(actual.left().getObjectRequest().range()).isEqualTo("bytes=0-2000");
        assertThat(file).hasBinaryContent(object);
    }

    private void append(byte[] bytes) {
        try {
            Files.write(file.toPath(), bytes, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void stream(AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> transformer, byte[] body)
        throws Exception {
        CompletableFuture<GetObjectResponse> future = transformer.prepare();
        transformer.onResponse(GetObjectResponse.builder().build());
        transformer.onStream(SdkPublisher.adapt(Flowable.just(ByteBuffer.wrap(body))));
        future.get(5, TimeUnit.SECONDS);
    }

    static Stream<Arguments> crtCases() {
        GetObjectRequest withUserIfMatch = getObjectRequest().toBuilder().ifMatch("*").build();
        GetObjectRequest withUnresumableRange = getObjectRequest().toBuilder().range("bytes=0-1,5-6").build();
        return Stream.of(
            Arguments.of("range resume", getObjectRequest(), false, ETAG_BAR, ETAG_BAR),
            Arguments.of("range resume, user If-Match", withUserIfMatch, false, ETAG_BAR, ETAG_BAR),
            Arguments.of("range resume, no token ETag", getObjectRequest(), false, null, null),
            Arguments.of("range resume, no token ETag, user If-Match", withUserIfMatch, false, null, "*"),
            Arguments.of("restart", getObjectRequest(), true, ETAG_BAR, null),
            Arguments.of("unresumable range", withUnresumableRange, false, ETAG_BAR, null)
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("crtCases")
    void toCrtDownloadFileRequest_shouldSetIfMatchOnlyOnRangeResume(String description,
                                                                    GetObjectRequest getObjectRequest,
                                                                    boolean restartFromBeginning,
                                                                    String s3ObjectEtag,
                                                                    String expectedIfMatch) {
        DownloadFileRequest downloadFileRequest = downloadFileRequest(getObjectRequest);

        GetObjectRequest actualRequest =
            toCrtDownloadFileRequest(resumableFileDownload(downloadFileRequest, S3_LAST_MODIFIED, s3ObjectEtag),
                                     headObjectResponse(S3_LAST_MODIFIED), downloadFileRequest, restartFromBeginning)
                .getObjectRequest();

        assertThat(actualRequest.ifMatch()).isEqualTo(expectedIfMatch);
    }

    @Test
    void toCrtDownloadFileRequest_restart_shouldUseNewResumeContext() {
        GetObjectRequest getObjectRequest = getObjectRequestWithCompletedFirstPart();
        DownloadFileRequest downloadFileRequest = downloadFileRequest(getObjectRequest);

        GetObjectRequest actualRequest =
            toCrtDownloadFileRequest(resumableFileDownload(downloadFileRequest, S3_LAST_MODIFIED, ETAG_BAR),
                                     headObjectResponse(S3_LAST_MODIFIED), downloadFileRequest, true)
                .getObjectRequest();

        MultipartDownloadResumeContext originalContext =
            MultipartDownloadUtils.multipartDownloadResumeContext(getObjectRequest).get();
        assertThat(MultipartDownloadUtils.multipartDownloadResumeContext(actualRequest))
            .hasValueSatisfying(ctx -> assertThat(ctx).isNotSameAs(originalContext)
                                                      .satisfies(c -> assertThat(c.completedParts()).isEmpty()));
    }

    private static void verifyActualGetObjectRequest(GetObjectRequest originalRequest, GetObjectRequest actualRequest,
                                                     String range) {
        assertThat(actualRequest.bucket()).isEqualTo(originalRequest.bucket());
        assertThat(actualRequest.key()).isEqualTo(originalRequest.key());
        assertThat(actualRequest.range()).isEqualTo(range);
    }

    private static HeadObjectResponse headObjectResponse(Instant s3ObjectLastModified) {
        return HeadObjectResponse
            .builder()
            .contentLength(2000L)
            .lastModified(s3ObjectLastModified)
            .eTag(ETAG_BAR)
            .build();
    }

    private static GetObjectRequest getObjectRequestWithCompletedFirstPart() {
        MultipartDownloadResumeContext resumeContext = new MultipartDownloadResumeContext();
        resumeContext.addCompletedPart(1);
        resumeContext.totalParts(2);
        resumeContext.response(GetObjectResponse.builder().eTag(ETAG_BAR).partsCount(2).build());
        return getObjectRequestWithResumeContext(resumeContext);
    }

    private static GetObjectRequest getObjectRequestWithResumeContext(MultipartDownloadResumeContext resumeContext) {
        return getObjectRequest().toBuilder()
                                 .overrideConfiguration(c -> c.putExecutionAttribute(MULTIPART_DOWNLOAD_RESUME_CONTEXT,
                                                                                     resumeContext))
                                 .build();
    }

    private DownloadFileRequest downloadFileRequest(GetObjectRequest getObjectRequest) {
        return DownloadFileRequest.builder()
                                  .getObjectRequest(getObjectRequest)
                                  .destination(file)
                                  .build();
    }

    private ResumableFileDownload resumableFileDownload(DownloadFileRequest downloadFileRequest,
                                                        Instant s3ObjectLastModified,
                                                        String s3ObjectEtag) {
        return ResumableFileDownload.builder()
                                    .bytesTransferred(file.length())
                                    .s3ObjectLastModified(s3ObjectLastModified)
                                    .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                    .s3ObjectEtag(s3ObjectEtag)
                                    .downloadFileRequest(downloadFileRequest)
                                    .build();
    }

    private ResumableFileDownload resumableFileDownloadWithCompletedParts(DownloadFileRequest downloadFileRequest,
                                                                          List<Integer> completedParts) {
        return resumableFileDownload(downloadFileRequest, S3_LAST_MODIFIED, ETAG_BAR)
            .copy(b -> b.completedParts(completedParts));
    }

    private static GetObjectRequest getObjectRequest() {
        return GetObjectRequest.builder()
                               .key("key")
                               .bucket("bucket")
                               .build();
    }
}
