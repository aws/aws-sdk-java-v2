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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static software.amazon.awssdk.services.s3.internal.crt.DefaultS3CrtAsyncClient.RESPONSE_FILE_PATH;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.internal.crt.S3CrtAsyncClient;
import software.amazon.awssdk.services.s3.model.ChecksumMode;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.RequestPayer;
import software.amazon.awssdk.testutils.RandomTempFile;
import software.amazon.awssdk.transfer.s3.S3TransferManager;
import software.amazon.awssdk.transfer.s3.model.ResumableFileDownload;
import software.amazon.awssdk.utils.CompletableFutureUtils;

/**
 * Verifies the HeadObject and GetObject requests that the Java-based and CRT-based transfer managers send to resume a paused
 * download.
 */
class S3TransferManagerDownloadResumeRequestTest {
    private static final String SSE_CUSTOMER_KEY = "QEFCQ0RFRkdISUpLTE1OT1BRUlNUVVZXWFlaW1xdXl8=";
    private static final String SSE_CUSTOMER_KEY_MD5 = "bWQ1LW9mLXRoZS1rZXk=";
    private static final String E_TAG = "\"etag\"";
    private static final Instant LAST_MODIFIED = Instant.parse("2026-09-28T12:00:00Z");
    private static final long OBJECT_SIZE = 8192L;

    private S3CrtAsyncClient mockS3Crt;
    private S3AsyncClient mockS3;
    private S3TransferManager tmCrt;
    private S3TransferManager tmJava;
    private File file;

    @BeforeEach
    public void methodSetup() throws IOException {
        file = RandomTempFile.createTempFile("test", UUID.randomUUID().toString());
        Files.write(file.toPath(), RandomStringUtils.randomAlphanumeric(1000).getBytes(StandardCharsets.UTF_8));
        TransferManagerConfiguration configuration = mock(TransferManagerConfiguration.class);
        mockS3Crt = mock(S3CrtAsyncClient.class);
        mockS3 = mock(S3AsyncClient.class);
        tmCrt = new CrtS3TransferManager(configuration, mockS3Crt, false);
        tmJava = new GenericS3TransferManager(mockS3, mock(UploadDirectoryHelper.class), configuration,
                                              mock(DownloadDirectoryHelper.class));
    }

    @AfterEach
    public void methodTeardown() {
        file.delete();
        tmCrt.close();
        tmJava.close();
    }

    enum TmType {
        JAVA, CRT
    }

    private static Stream<Arguments> transferManagers() {
        return Stream.of(Arguments.of(TmType.JAVA), Arguments.of(TmType.CRT));
    }

    private S3TransferManager tm(TmType tmType) {
        return tmType == TmType.JAVA ? tmJava : tmCrt;
    }

    private S3AsyncClient client(TmType tmType) {
        return tmType == TmType.JAVA ? mockS3 : mockS3Crt;
    }

    @ParameterizedTest
    @MethodSource("transferManagers")
    void resumeDownloadFile_deserializedSseCTokenWithoutKey_shouldThrowBeforeAnyS3Call(TmType tmType) {
        ResumableFileDownload deserialized = ResumableFileDownload.fromString(sseCustomerResumableDownload().serializeToString());

        assertThat(deserialized.downloadFileRequest().getObjectRequest().sseCustomerKey()).isNull();
        assertThatThrownBy(() -> tm(tmType).resumeDownloadFile(deserialized))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("GetObjectRequest")
            .hasMessageContaining("sseCustomerKey")
            .hasMessageNotContaining(SSE_CUSTOMER_KEY)
            .hasMessageNotContaining(SSE_CUSTOMER_KEY_MD5);

        verifyNoInteractions(mockS3, mockS3Crt);
    }

    @ParameterizedTest
    @MethodSource("transferManagers")
    @SuppressWarnings("unchecked")
    void resumeDownloadFile_deserializedSseCTokenWithKeySupplied_shouldPassValidation(TmType tmType) {
        SdkClientException headFailure = SdkClientException.create("head failed");
        when(client(tmType).headObject(any(Consumer.class))).thenReturn(CompletableFutureUtils.failedFuture(headFailure));
        ResumableFileDownload resumable = ResumableFileDownload.fromString(sseCustomerResumableDownload().serializeToString());

        ResumableFileDownload withKey = resumable.copy(b -> b.downloadFileRequest(resumable.downloadFileRequest().copy(
            r -> r.getObjectRequest(resumable.downloadFileRequest().getObjectRequest()
                                             .copy(g -> g.sseCustomerKey(SSE_CUSTOMER_KEY))))));

        assertThatThrownBy(() -> tm(tmType).resumeDownloadFile(withKey).completionFuture().join())
            .hasRootCause(headFailure);
        verify(client(tmType)).headObject(any(Consumer.class));
    }

    @ParameterizedTest
    @MethodSource("transferManagers")
    @SuppressWarnings("unchecked")
    void resumeDownloadFile_sseCKeyAsOverrideHeader_shouldPassValidation(TmType tmType) {
        SdkClientException headFailure = SdkClientException.create("head failed");
        when(client(tmType).headObject(any(Consumer.class))).thenReturn(CompletableFutureUtils.failedFuture(headFailure));
        ResumableFileDownload resumable = sseCustomerResumableDownload();
        AwsRequestOverrideConfiguration keyHeader =
            AwsRequestOverrideConfiguration.builder()
                                           .putHeader("X-Amz-Server-Side-Encryption-Customer-Key", SSE_CUSTOMER_KEY)
                                           .build();
        GetObjectRequest withHeader = resumable.downloadFileRequest().getObjectRequest()
                                               .copy(g -> g.sseCustomerKey(null).overrideConfiguration(keyHeader));
        ResumableFileDownload withHeaderToken = resumable.copy(
            b -> b.downloadFileRequest(resumable.downloadFileRequest().copy(r -> r.getObjectRequest(withHeader))));

        assertThatThrownBy(() -> tm(tmType).resumeDownloadFile(withHeaderToken).completionFuture().join())
            .hasRootCause(headFailure);
    }

    @ParameterizedTest
    @MethodSource("transferManagers")
    @SuppressWarnings("unchecked")
    void resumeDownloadFile_shouldSendHeadObjectForTheObjectBeingDownloaded(TmType tmType) {
        when(client(tmType).headObject(any(Consumer.class))).thenReturn(new CompletableFuture<>());
        AwsCredentialsProvider credentialsProvider = StaticCredentialsProvider.create(AwsBasicCredentials.create("akid", "skid"));
        Duration apiCallTimeout = Duration.ofSeconds(42);
        GetObjectRequest getObjectRequest =
            GetObjectRequest.builder()
                            .bucket("bucket")
                            .key("key")
                            .versionId("version")
                            .sseCustomerAlgorithm("AES256")
                            .sseCustomerKey(SSE_CUSTOMER_KEY)
                            .sseCustomerKeyMD5(SSE_CUSTOMER_KEY_MD5)
                            .requestPayer(RequestPayer.REQUESTER)
                            .expectedBucketOwner("111122223333")
                            .range("bytes=0-99")
                            .ifMatch(E_TAG)
                            .ifNoneMatch("\"other\"")
                            .ifModifiedSince(LAST_MODIFIED)
                            .ifUnmodifiedSince(LAST_MODIFIED)
                            .checksumMode(ChecksumMode.ENABLED)
                            .overrideConfiguration(o -> o.putHeader("x-amz-custom", "value")
                                                         .putHeader("range", "bytes=0-99")
                                                         .putHeader("If-Match", E_TAG)
                                                         .putHeader("if-none-match", E_TAG)
                                                         .putHeader("If-Modified-Since", "Mon, 28 Sep 2026 12:00:00 GMT")
                                                         .putHeader("IF-UNMODIFIED-SINCE", "Mon, 28 Sep 2026 12:00:00 GMT")
                                                         .putHeader("x-amz-checksum-mode", "ENABLED")
                                                         .putRawQueryParameter("partNumber", "2")
                                                         .credentialsProvider(credentialsProvider)
                                                         .apiCallTimeout(apiCallTimeout)
                                                         .putExecutionAttribute(RESPONSE_FILE_PATH, file.toPath()))
                            .build();

        tm(tmType).resumeDownloadFile(token(getObjectRequest, E_TAG));

        HeadObjectRequest headObjectRequest = capturedHeadObjectRequest(tmType);
        HeadObjectRequest expected = HeadObjectRequest.builder()
                                                      .bucket("bucket")
                                                      .key("key")
                                                      .versionId("version")
                                                      .sseCustomerAlgorithm("AES256")
                                                      .sseCustomerKey(SSE_CUSTOMER_KEY)
                                                      .sseCustomerKeyMD5(SSE_CUSTOMER_KEY_MD5)
                                                      .requestPayer(RequestPayer.REQUESTER)
                                                      .expectedBucketOwner("111122223333")
                                                      .build();
        assertThat(headObjectRequest.toBuilder().overrideConfiguration((AwsRequestOverrideConfiguration) null).build())
            .isEqualTo(expected);
        assertThat(headObjectRequest.overrideConfiguration()).hasValueSatisfying(o -> {
            assertThat(o.headers()).containsOnlyKeys("x-amz-custom");
            assertThat(o.rawQueryParameters()).isEmpty();
            assertThat(o.executionAttributes().getAttributes()).isEmpty();
            assertThat(o.credentialsProvider()).hasValueSatisfying(p -> assertThat(p).isSameAs(credentialsProvider));
            assertThat(o.apiCallTimeout()).hasValue(apiCallTimeout);
        });
    }

    static Stream<Arguments> ifUnmodifiedSinceCases() {
        Instant earlier = LAST_MODIFIED.minusSeconds(60);
        Instant later = LAST_MODIFIED.plusSeconds(60);
        Stream.Builder<Arguments> cases = Stream.builder();
        for (TmType tmType : TmType.values()) {
            // client, restart, the caller's If-Unmodified-Since, expected If-Unmodified-Since
            cases.add(Arguments.of(tmType, false, earlier, earlier));
            cases.add(Arguments.of(tmType, true, earlier, earlier));
            cases.add(Arguments.of(tmType, false, later, LAST_MODIFIED));
        }
        return cases.build();
    }

    @ParameterizedTest(name = "{0} client, restart: {1}, If-Unmodified-Since: {2}")
    @MethodSource("ifUnmodifiedSinceCases")
    @SuppressWarnings("unchecked")
    void resumeDownloadFile_shouldSendEarlierOfCallerAndObjectIfUnmodifiedSince(TmType tmType,
                                                                              boolean restart,
                                                                              Instant callerIfUnmodifiedSince,
                                                                              Instant expected) {
        stubHeadObject(tmType, headObjectResponse().build());
        stubGetObject(tmType);
        GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                                                            .bucket("bucket")
                                                            .key("key")
                                                            .ifUnmodifiedSince(callerIfUnmodifiedSince)
                                                            .build();
        // A token for an object with a different ETag restarts the download.
        String tokenETag = restart ? "\"replaced\"" : E_TAG;

        tm(tmType).resumeDownloadFile(token(getObjectRequest, tokenETag)).completionFuture().join();

        GetObjectRequest actual = capturedGetObjectRequest(tmType);
        assertThat(actual.range()).isEqualTo(restart ? null : "bytes=" + file.length() + "-" + OBJECT_SIZE);
        assertThat(actual.ifUnmodifiedSince()).isEqualTo(expected);
    }

    @ParameterizedTest
    @MethodSource("transferManagers")
    void resumeDownloadFile_headObjectWithoutContentLength_shouldRestartFromBeginning(TmType tmType) {
        stubHeadObject(tmType, headObjectResponse().contentLength(null).build());
        stubGetObject(tmType);
        ResumableFileDownload token = token(GetObjectRequest.builder().bucket("bucket").key("key").build(), E_TAG);

        assertThat(tm(tmType).resumeDownloadFile(token).completionFuture()).succeedsWithin(Duration.ofSeconds(10));

        assertThat(capturedGetObjectRequest(tmType).range()).isNull();
    }

    private ResumableFileDownload sseCustomerResumableDownload() {
        GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                                                            .bucket("bucket")
                                                            .key("key")
                                                            .sseCustomerAlgorithm("AES256")
                                                            .sseCustomerKey(SSE_CUSTOMER_KEY)
                                                            .sseCustomerKeyMD5(SSE_CUSTOMER_KEY_MD5)
                                                            .build();
        return ResumableFileDownload.builder()
                                    .downloadFileRequest(r -> r.getObjectRequest(getObjectRequest).destination(file))
                                    .bytesTransferred(file.length())
                                    .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                    .s3ObjectLastModified(Instant.now())
                                    .build();
    }

    private ResumableFileDownload token(GetObjectRequest getObjectRequest, String s3ObjectEtag) {
        return ResumableFileDownload.builder()
                                    .downloadFileRequest(r -> r.getObjectRequest(getObjectRequest).destination(file))
                                    .bytesTransferred(file.length())
                                    .fileLastModified(Instant.ofEpochMilli(file.lastModified()))
                                    .s3ObjectLastModified(LAST_MODIFIED)
                                    .s3ObjectEtag(s3ObjectEtag)
                                    .build();
    }

    private static HeadObjectResponse.Builder headObjectResponse() {
        return HeadObjectResponse.builder()
                                 .eTag(E_TAG)
                                 .lastModified(LAST_MODIFIED)
                                 .contentLength(OBJECT_SIZE);
    }

    @SuppressWarnings("unchecked")
    private void stubHeadObject(TmType tmType, HeadObjectResponse headObjectResponse) {
        when(client(tmType).headObject(any(Consumer.class))).thenReturn(CompletableFuture.completedFuture(headObjectResponse));
    }

    @SuppressWarnings("unchecked")
    private void stubGetObject(TmType tmType) {
        when(client(tmType).getObject(any(GetObjectRequest.class), any(AsyncResponseTransformer.class)))
            .thenReturn(CompletableFuture.completedFuture(GetObjectResponse.builder().build()));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private HeadObjectRequest capturedHeadObjectRequest(TmType tmType) {
        ArgumentCaptor<Consumer<HeadObjectRequest.Builder>> captor = ArgumentCaptor.forClass((Class) Consumer.class);
        verify(client(tmType)).headObject(captor.capture());
        HeadObjectRequest.Builder builder = HeadObjectRequest.builder();
        captor.getValue().accept(builder);
        return builder.build();
    }

    @SuppressWarnings("unchecked")
    private GetObjectRequest capturedGetObjectRequest(TmType tmType) {
        ArgumentCaptor<GetObjectRequest> captor = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(client(tmType)).getObject(captor.capture(), any(AsyncResponseTransformer.class));
        return captor.getValue();
    }
}
