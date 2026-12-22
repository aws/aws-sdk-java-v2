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

package software.amazon.awssdk.services.s3.internal.multipart;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.services.s3.multipart.S3MultipartExecutionAttribute.MULTIPART_DOWNLOAD_RESUME_CONTEXT;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.reactivestreams.Subscriber;
import org.testng.collections.Sets;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.FileTransformerConfiguration;
import software.amazon.awssdk.core.SplittingTransformerConfiguration;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.internal.multipart.utils.MultipartDownloadTestUtils;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

@WireMockTest
class ParallelMultipartDownloaderSubscriberWiremockTest {

    private final String testBucket = "test-bucket";
    private final String testKey = "test-key";

    private S3AsyncClient s3AsyncClient;
    private MultipartDownloadTestUtils utils;
    private FileSystem fileSystem;
    private Path testFile;

    @BeforeEach
    void init(WireMockRuntimeInfo wiremock) throws Exception {
        s3AsyncClient = S3AsyncClient.builder()
                                     .credentialsProvider(StaticCredentialsProvider.create(
                                         AwsBasicCredentials.create("key", "secret")))
                                     .region(Region.US_WEST_2)
                                     .endpointOverride(URI.create("http://localhost:" + wiremock.getHttpPort()))
                                     .serviceConfiguration(S3Configuration.builder()
                                                                          .pathStyleAccessEnabled(true)
                                                                          .build())
                                     .build();
        utils = new MultipartDownloadTestUtils(testBucket, testKey, "test-etag");
        fileSystem = Jimfs.newFileSystem(Configuration.unix());
        testFile = fileSystem.getPath("/test-file.txt");
        Files.createDirectories(testFile.getParent());
        Files.createFile(testFile);
    }

    @AfterEach
    void tearDown() throws Exception {
        fileSystem.close();
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 4, 5, 6, 7, 8, 9, 10, 49, // less than maxInFlightParts
                         50, // == maxInFlightParts
                         51, 100, 101 // more than  maxInFlightParts
    })
    void happyPath_multipartDownload(int numParts) throws Exception {
        int partSize = 1024;
        byte[] expectedBody = utils.stubAllParts(testBucket, testKey, numParts, partSize);

        AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> transformer =
            AsyncResponseTransformer.toFile(testFile, FileTransformerConfiguration.defaultCreateOrReplaceExisting());
        AsyncResponseTransformer.SplitResult<GetObjectResponse, GetObjectResponse> split = transformer.split(
            SplittingTransformerConfiguration.builder()
                                             .bufferSizeInBytes(1024 * 32L)
                                             .build());

        CompletableFuture<GetObjectResponse> resultFuture = new CompletableFuture<>();
        Subscriber<AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>> subscriber =
            new ParallelMultipartDownloaderSubscriber(s3AsyncClient,
                                                      GetObjectRequest.builder()
                                                                       .bucket(testBucket)
                                                                       .key(testKey)
                                                                       .build(),
                                                      resultFuture,
                                                      50);

        split.publisher().subscribe(subscriber);
        GetObjectResponse getObjectResponse = resultFuture.join();

        assertThat(Files.exists(testFile)).isTrue();
        byte[] actualBody = Files.readAllBytes(testFile);
        assertThat(actualBody).isEqualTo(expectedBody);
        assertThat(getObjectResponse).isNotNull();
        utils.verifyCorrectAmountOfRequestsMade(numParts);
    }

    @Test
    void singlePartObject_shouldCompleteWithoutMultipart() throws Exception {
        int partSize = 1024;
        byte[] expectedBody = utils.stubSinglePart(testBucket, testKey, partSize);

        AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> transformer =
            AsyncResponseTransformer.toFile(testFile, FileTransformerConfiguration.defaultCreateOrReplaceExisting());
        AsyncResponseTransformer.SplitResult<GetObjectResponse, GetObjectResponse> split = transformer.split(
            SplittingTransformerConfiguration.builder()
                                             .bufferSizeInBytes(1024 * 32L)
                                             .build());

        CompletableFuture<GetObjectResponse> resultFuture = new CompletableFuture<>();
        Subscriber<AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>> subscriber =
            new ParallelMultipartDownloaderSubscriber(s3AsyncClient,
                                                      GetObjectRequest.builder()
                                                                       .bucket(testBucket)
                                                                       .key(testKey)
                                                                       .build(),
                                                      resultFuture,
                                                      50);

        split.publisher().subscribe(subscriber);
        GetObjectResponse getObjectResponse = resultFuture.join();

        assertThat(Files.exists(testFile)).isTrue();
        byte[] actualBody = Files.readAllBytes(testFile);
        assertThat(actualBody).isEqualTo(expectedBody);
        assertThat(getObjectResponse).isNotNull();
        utils.verifyCorrectAmountOfRequestsMade(1);
    }

    @Test
    void whenPartsAlreadyCompleted_shouldDownloadOnlyMissingParts() throws Exception {
        int partSize = 1024;
        int numParts = 90;

        // make sure the file contains all zero
        Files.write(testFile, new byte[partSize * numParts]);

        Set<Integer> completedParts = Sets.newHashSet(5, 12, 23, 34, 45, 56, 67, 78, 81, 89);
        byte[] expectedBody = stubAllPartsWithCompleted(testBucket, testKey, numParts, partSize, completedParts);

        FileTransformerConfiguration fileTransformerConfiguration = FileTransformerConfiguration
            .builder()
            .fileWriteOption(FileTransformerConfiguration.FileWriteOption.WRITE_TO_POSITION)
            .failureBehavior(FileTransformerConfiguration.FailureBehavior.DELETE)
            .position(0L)
            .build();

        AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> transformer =
            AsyncResponseTransformer.toFile(testFile, fileTransformerConfiguration);

        AsyncResponseTransformer.SplitResult<GetObjectResponse, GetObjectResponse> split = transformer.split(
            SplittingTransformerConfiguration.builder()
                                             .bufferSizeInBytes(1024 * 32L)
                                             .build());

        MultipartDownloadResumeContext context = new MultipartDownloadResumeContext(completedParts, 0L);
        CompletableFuture<GetObjectResponse> resultFuture = new CompletableFuture<>();
        Subscriber<AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>> subscriber =
            new ParallelMultipartDownloaderSubscriber(
                s3AsyncClient,
                GetObjectRequest.builder()
                                .overrideConfiguration(c -> c.putExecutionAttribute(MULTIPART_DOWNLOAD_RESUME_CONTEXT, context))
                                .bucket(testBucket)
                                .key(testKey)
                                .build(),
                resultFuture,
                50);

        split.publisher().subscribe(subscriber);
        GetObjectResponse getObjectResponse = resultFuture.join();

        assertThat(Files.exists(testFile)).isTrue();
        byte[] actualBody = Files.readAllBytes(testFile);
        assertThat(actualBody).isEqualTo(expectedBody);
        assertThat(getObjectResponse).isNotNull();

        verifyCorrectRequestsMade(numParts, completedParts);
    }

    @Test
    void whenResumingAfterFirstPart_shouldSendIfMatchWithResumedETagOnRemainingParts() throws Exception {
        int partSize = 1024;
        int numParts = 3;
        Files.write(testFile, new byte[partSize * numParts]);
        stubAllPartsWithCompleted(testBucket, testKey, numParts, partSize, Sets.newHashSet(1));

        MultipartDownloadResumeContext context = new MultipartDownloadResumeContext(Sets.newHashSet(1), (long) partSize);
        context.totalParts(numParts);
        context.response(GetObjectResponse.builder().eTag("test-etag").partsCount(numParts).build());

        FileTransformerConfiguration fileTransformerConfiguration = FileTransformerConfiguration
            .builder()
            .fileWriteOption(FileTransformerConfiguration.FileWriteOption.WRITE_TO_POSITION)
            .failureBehavior(FileTransformerConfiguration.FailureBehavior.LEAVE)
            .position(0L)
            .build();
        AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> transformer =
            AsyncResponseTransformer.toFile(testFile, fileTransformerConfiguration);
        AsyncResponseTransformer.SplitResult<GetObjectResponse, GetObjectResponse> split = transformer.split(
            SplittingTransformerConfiguration.builder()
                                             .bufferSizeInBytes(1024 * 32L)
                                             .build());

        CompletableFuture<GetObjectResponse> resultFuture = new CompletableFuture<>();
        Subscriber<AsyncResponseTransformer<GetObjectResponse, GetObjectResponse>> subscriber =
            new ParallelMultipartDownloaderSubscriber(
                s3AsyncClient,
                GetObjectRequest.builder()
                                .overrideConfiguration(c -> c.putExecutionAttribute(MULTIPART_DOWNLOAD_RESUME_CONTEXT, context))
                                .bucket(testBucket)
                                .key(testKey)
                                .build(),
                resultFuture,
                50);

        split.publisher().subscribe(subscriber);
        resultFuture.join();

        verify(getRequestedFor(urlMatching(".*partNumber=2\\b.*")).withHeader("If-Match", equalTo("test-etag")));
        verify(getRequestedFor(urlMatching(".*partNumber=3\\b.*")).withHeader("If-Match", equalTo("test-etag")));
    }

    /**
     * Pauses the download by cancelling it once {@code completedPartsAtPause} parts are in the resume context, and resumes it
     * right away while the paused download's callbacks are still running.
     */
    @ParameterizedTest(name = "{0} parts, paused with {1} completed")
    @CsvSource({
        "3, 1", "3, 2", "3, 3", // less than maxInFlightParts
        "60, 1", "60, 30", "60, 60" // more than maxInFlightParts
    })
    void whenPausedThenResumed_shouldDownloadWholeFile(int numParts, int completedPartsAtPause) throws Exception {
        int partSize = 1024;
        byte[] expectedBody = utils.stubAllParts(testBucket, testKey, numParts, partSize);
        CompletableFuture<GetObjectResponse> pausedResult = new CompletableFuture<>();
        CompletableFuture<GetObjectResponse> resumedResult = new CompletableFuture<>();
        List<Integer> partsCompletedBeforeResume = new CopyOnWriteArrayList<>();
        AtomicBoolean paused = new AtomicBoolean();
        MultipartDownloadResumeContext context = new MultipartDownloadResumeContext() {
            @Override
            public void addCompletedPart(int partNumber) {
                super.addCompletedPart(partNumber);
                if (completedParts().size() >= completedPartsAtPause && paused.compareAndSet(false, true)) {
                    pausedResult.cancel(true);
                    partsCompletedBeforeResume.addAll(completedParts());
                    downloadToFile(this, resumedResult, FileTransformerConfiguration
                        .builder()
                        .fileWriteOption(FileTransformerConfiguration.FileWriteOption.WRITE_TO_POSITION)
                        .failureBehavior(FileTransformerConfiguration.FailureBehavior.LEAVE)
                        .position(0L)
                        .build());
                }
            }
        };

        downloadToFile(context, pausedResult, FileTransformerConfiguration.defaultCreateOrReplaceExisting());
        GetObjectResponse getObjectResponse = resumedResult.get(10, TimeUnit.SECONDS);

        assertThat(getObjectResponse.partsCount()).isEqualTo(numParts);
        assertThat(Files.readAllBytes(testFile)).isEqualTo(expectedBody);
        assertThat(context.isComplete()).isTrue();
        assertThat(context.bytesToLastCompletedParts()).isEqualTo((long) numParts * partSize);
        for (int part : partsCompletedBeforeResume) {
            verify(1, getRequestedFor(urlMatching(String.format(".*partNumber=%d\\b.*", part))));
        }
    }

    private void downloadToFile(MultipartDownloadResumeContext context, CompletableFuture<GetObjectResponse> resultFuture,
                                FileTransformerConfiguration fileTransformerConfiguration) {
        AsyncResponseTransformer<GetObjectResponse, GetObjectResponse> transformer =
            AsyncResponseTransformer.toFile(testFile, fileTransformerConfiguration);
        GetObjectRequest request =
            GetObjectRequest.builder()
                            .overrideConfiguration(c -> c.putExecutionAttribute(MULTIPART_DOWNLOAD_RESUME_CONTEXT, context))
                            .bucket(testBucket)
                            .key(testKey)
                            .build();
        transformer.split(c -> c.bufferSizeInBytes(1024 * 32L))
                   .publisher()
                   .subscribe(new ParallelMultipartDownloaderSubscriber(s3AsyncClient, request, resultFuture, 50));
    }

    private void verifyCorrectRequestsMade(int numParts, Set<Integer> completedParts) {
        String urlTemplate = ".*partNumber=%d\\b.*";
        for (int i = 1; i <= numParts; i++) {
            if (completedParts.contains(i)) {
                verify(0, getRequestedFor(urlMatching(String.format(urlTemplate, i))));
            } else {
                verify(getRequestedFor(urlMatching(String.format(urlTemplate, i))));
            }
        }
        verify(0, getRequestedFor(urlMatching(String.format(urlTemplate, numParts + 1))));

    }

    private byte[] stubAllPartsWithCompleted(String testBucket, String testKey, int amountOfPartToTest, int partSize,
                                             Set<Integer> completedParts) {
        byte[] expectedBody = new byte[amountOfPartToTest * partSize];
        for (int i = 0; i < amountOfPartToTest; i++) {
            if (completedParts.contains(i + 1)) {
                // fill with zero
                byte[] individualBody = new byte[partSize];
                System.arraycopy(individualBody, 0, expectedBody, i * partSize, individualBody.length);
            } else {
                byte[] individualBody = utils.stubForPart(testBucket, testKey, i + 1, amountOfPartToTest, partSize);
                System.arraycopy(individualBody, 0, expectedBody, i * partSize, individualBody.length);
            }
        }
        return expectedBody;

    }


}