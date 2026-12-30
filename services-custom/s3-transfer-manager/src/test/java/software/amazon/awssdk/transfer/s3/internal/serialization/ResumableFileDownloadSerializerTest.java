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

package software.amazon.awssdk.transfer.s3.internal.serialization;

import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.utils.DateUtils.parseIso8601Date;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.services.s3.model.ChecksumMode;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.RequestPayer;
import software.amazon.awssdk.testutils.RandomTempFile;
import software.amazon.awssdk.transfer.s3.model.DownloadFileRequest;
import software.amazon.awssdk.transfer.s3.model.ResumableFileDownload;
import software.amazon.awssdk.transfer.s3.progress.LoggingTransferListener;

class ResumableFileDownloadSerializerTest {

    private static final Path PATH = RandomTempFile.randomUncreatedFile().toPath();
    private static final Instant DATE1 = parseIso8601Date("2022-05-13T21:55:52.529Z");
    private static final Instant DATE2 = parseIso8601Date("2022-05-15T21:50:11.308Z");
    private static final Map<String, GetObjectRequest> GET_OBJECT_REQUESTS;
    private static final String ETAG = "acbd18db4cc2f85cedef654fccc4a4d8";

    static {
        Map<String, GetObjectRequest> requests = new HashMap<>();
        requests.put("EMPTY", GetObjectRequest.builder().build());
        requests.put("STANDARD", GetObjectRequest.builder().bucket("BUCKET").key("KEY").build());
        requests.put("ALL_TYPES", GetObjectRequest.builder()
                                                  .bucket("BUCKET")
                                                  .key("KEY")
                                                  .partNumber(1)
                                                  .ifModifiedSince(parseIso8601Date("2020-01-01T12:10:30Z"))
                                                  .checksumMode(ChecksumMode.ENABLED)
                                                  .requestPayer(RequestPayer.REQUESTER)
                                                  .build());
        GET_OBJECT_REQUESTS = Collections.unmodifiableMap(requests);
    }

    @ParameterizedTest
    @MethodSource("downloadObjects")
    void serializeDeserialize_ShouldWorkForAllDownloads(ResumableFileDownload download) {
        byte[] serializedDownload = ResumableFileDownloadSerializer.toJson(download);
        ResumableFileDownload deserializedDownload = ResumableFileDownloadSerializer.fromJson(serializedDownload);

        assertThat(deserializedDownload).isEqualTo(download);
    }

    @Test
    void serializeDeserialize_fromStoredString_ShouldWork() {
        ResumableFileDownload download =
            ResumableFileDownload.builder()
                                 .downloadFileRequest(d -> d.destination(Paths.get("test/request"))
                                                            .getObjectRequest(GET_OBJECT_REQUESTS.get("ALL_TYPES")))
                                 .bytesTransferred(1000L)
                                 .fileLastModified(parseIso8601Date("2022-03-08T10:15:30Z"))
                                 .s3ObjectEtag(ETAG)
                                 .totalSizeInBytes(5000L)
                                 .s3ObjectLastModified(parseIso8601Date("2022-03-10T08:21:00Z"))
                                 .build();

        byte[] serializedDownload = ResumableFileDownloadSerializer.toJson(download);
        assertThat(new String(serializedDownload, StandardCharsets.UTF_8)).isEqualTo(SERIALIZED_DOWNLOAD_OBJECT);

        ResumableFileDownload deserializedDownload =
            ResumableFileDownloadSerializer.fromJson(SERIALIZED_DOWNLOAD_OBJECT.getBytes(StandardCharsets.UTF_8));
        assertThat(deserializedDownload).isEqualTo(download);
    }

    @Test
    void serializeDeserialize_DoesNotPersistConfiguration() {
        ResumableFileDownload download =
            ResumableFileDownload.builder()
                                 .downloadFileRequest(d -> d.destination(PATH)
                                                            .getObjectRequest(GET_OBJECT_REQUESTS.get("STANDARD"))
                                                            .addTransferListener(LoggingTransferListener.create()))
                                 .bytesTransferred(1000L)
                                 .build();

        byte[] serializedDownload = ResumableFileDownloadSerializer.toJson(download);
        ResumableFileDownload deserializedDownload = ResumableFileDownloadSerializer.fromJson(serializedDownload);

        DownloadFileRequest fileRequestWithoutConfig =
            download.downloadFileRequest().copy(r -> r.transferListeners((List) null));
        assertThat(deserializedDownload).isEqualTo(download.copy(d -> d.downloadFileRequest(fileRequestWithoutConfig)));
    }

    @Test
    void serializeDeserialize_DoesNotPersistRequestOverrideConfiguration() {
        GetObjectRequest requestWithOverride =
            GetObjectRequest.builder()
                            .bucket("BUCKET")
                            .key("KEY")
                            .overrideConfiguration(c -> c.apiCallAttemptTimeout(Duration.ofMillis(20)).build())
                            .build();

        DownloadFileRequest downloadFileRequest = DownloadFileRequest.builder()
                                                                     .destination(PATH)
                                                                     .getObjectRequest(requestWithOverride)
                                                                     .build();

        ResumableFileDownload download = ResumableFileDownload.builder()
                                                              .downloadFileRequest(downloadFileRequest)
                                                              .build();

        byte[] serializedDownload = ResumableFileDownloadSerializer.toJson(download);
        ResumableFileDownload deserializedDownload = ResumableFileDownloadSerializer.fromJson(serializedDownload);

        GetObjectRequest requestWithoutOverride =
            requestWithOverride.copy(r -> r.overrideConfiguration((AwsRequestOverrideConfiguration) null));
        DownloadFileRequest fileRequestCopy = downloadFileRequest.copy(r -> r.getObjectRequest(requestWithoutOverride));
        assertThat(deserializedDownload).isEqualTo(download.copy(d -> d.downloadFileRequest(fileRequestCopy)));
    }

    @Test
    void serializeDeserialize_withCompletedParts_persistCompletedParts() {
        ResumableFileDownload download =
            ResumableFileDownload.builder()
                                 .downloadFileRequest(d -> d.destination(Paths.get("test/request"))
                                                            .getObjectRequest(GET_OBJECT_REQUESTS.get("ALL_TYPES")))
                                 .bytesTransferred(1000L)
                                 .fileLastModified(parseIso8601Date("2022-03-08T10:15:30Z"))
                                 .s3ObjectEtag(ETAG)
                                 .totalSizeInBytes(5000L)
                                 .s3ObjectLastModified(parseIso8601Date("2022-03-10T08:21:00Z"))
                                 .completedParts(Arrays.asList(1, 2, 3))
                                 .build();
        byte[] serializedDownload = ResumableFileDownloadSerializer.toJson(download);
        assertThat(new String(serializedDownload, StandardCharsets.UTF_8))
            .isEqualTo(SERIALIZED_DOWNLOAD_OBJECT_WITH_COMPLETED_PARTS);

        ResumableFileDownload deserializedDownload = ResumableFileDownloadSerializer.fromJson(
            SERIALIZED_DOWNLOAD_OBJECT_WITH_COMPLETED_PARTS.getBytes(StandardCharsets.UTF_8));
        assertThat(deserializedDownload).isEqualTo(download);

    }

    @ParameterizedTest(name = "bytesTransferred={0}, totalSizeInBytes={1}, range={2}")
    @CsvSource({
        "5000, 5000, ",
        "5000, 3000, ",
        "5000, , ",
        // The total size can be the size of the object or of the response.
        "3000, 5000, bytes=1000-3999",
        "4000, 5000, bytes=1000-",
        "3000, 5000, bytes=-3000",
        "3000, 3000, bytes=100000-102999"
    })
    void deserialize_noFormatVersionAndFileCanBeComplete_shouldOmitLastModified(long bytesTransferred, Long totalSize,
                                                                                String range) {
        ResumableFileDownload download = downloadWithRange(bytesTransferred, totalSize, range);

        assertThat(ResumableFileDownloadSerializer.fromJson(withoutFormatVersion(download)))
            .isEqualTo(download.copy(d -> d.s3ObjectLastModified(null)));
        assertThat(ResumableFileDownloadSerializer.fromJson(ResumableFileDownloadSerializer.toJson(download)))
            .isEqualTo(download);
    }

    @ParameterizedTest(name = "bytesTransferred={0}, totalSizeInBytes={1}, range={2}")
    @CsvSource({
        "4999, 5000, ",
        "2999, 5000, bytes=1000-3999",
        "3999, 5000, bytes=1000-",
        "2999, 5000, bytes=-3000",
        "2999, 3000, bytes=100000-102999"
    })
    void deserialize_noFormatVersionAndBytesMissing_shouldKeepLastModified(long bytesTransferred, Long totalSize, String range) {
        ResumableFileDownload download = downloadWithRange(bytesTransferred, totalSize, range);

        assertThat(ResumableFileDownloadSerializer.fromJson(withoutFormatVersion(download))).isEqualTo(download);
    }

    private static ResumableFileDownload downloadWithRange(long bytesTransferred, Long totalSize, String range) {
        GetObjectRequest request = GetObjectRequest.builder().bucket("BUCKET").key("KEY").range(range).build();
        return resumableFileDownload(bytesTransferred, totalSize, DATE1, DATE2, ETAG, downloadRequest(PATH, request));
    }

    private static String withoutFormatVersion(ResumableFileDownload download) {
        String json = new String(ResumableFileDownloadSerializer.toJson(download), StandardCharsets.UTF_8);
        return json.replace("\"formatVersion\":1,", "");
    }

    public static Collection<ResumableFileDownload> downloadObjects() {
        return Stream.of(differentDownloadSettings(),
                         differentGetObjects())
                     .flatMap(Collection::stream).collect(Collectors.toList());
    }

    private static List<ResumableFileDownload> differentGetObjects() {
        return GET_OBJECT_REQUESTS.values()
                                  .stream()
                                  .map(request -> resumableFileDownload(1000L, null, DATE1, null, null, downloadRequest(PATH,
                                                                                                                   request)))
                                  .collect(Collectors.toList());
    }

    private static List<ResumableFileDownload> differentDownloadSettings() {
        DownloadFileRequest request = downloadRequest(PATH, GET_OBJECT_REQUESTS.get("STANDARD"));
        return Arrays.asList(
            resumableFileDownload(null, null, null, null, null, request),
            resumableFileDownload(1000L, null, null, null, null, request),
            resumableFileDownload(1000L, null, DATE1, null, null, request),
            resumableFileDownload(1000L, 2000L, DATE1, DATE2, null, request),
            resumableFileDownload(Long.MAX_VALUE, Long.MAX_VALUE, DATE1, DATE2, null, request),
            resumableFileDownload(1000L, 2000L, DATE1, DATE2, null, request, Arrays.asList(1, 2, 3)),
            resumableFileDownload(1000L, 2000L, DATE1, DATE2, ETAG, request, Arrays.asList(1, 2, 3)),
            resumableFileDownload(1000L, 2000L, DATE1, DATE2, ETAG, request),
            resumableFileDownload(1000L, 2000L, DATE1, null, ETAG, request)
        );
    }

    private static ResumableFileDownload resumableFileDownload(Long bytesTransferred,
                                                               Long totalSizeInBytes,
                                                               Instant fileLastModified,
                                                               Instant s3ObjectLastModified,
                                                               String s3ObjectEtag,
                                                               DownloadFileRequest request) {
        ResumableFileDownload.Builder builder = ResumableFileDownload.builder()
                                                                     .downloadFileRequest(request)
                                                                     .bytesTransferred(bytesTransferred);
        if (totalSizeInBytes != null) {
            builder.totalSizeInBytes(totalSizeInBytes);
        }
        if (fileLastModified != null) {
            builder.fileLastModified(fileLastModified);
        }
        if (s3ObjectLastModified != null) {
            builder.s3ObjectLastModified(s3ObjectLastModified);
        }
        if (s3ObjectEtag != null) {
            builder.s3ObjectEtag(s3ObjectEtag);
        }
        return builder.build();
    }
    private static ResumableFileDownload resumableFileDownload(Long bytesTransferred,
                                                               Long totalSizeInBytes,
                                                               Instant fileLastModified,
                                                               Instant s3ObjectLastModified,
                                                               String s3ObjectEtag,
                                                               DownloadFileRequest request,
                                                               List<Integer> completedParts) {
        ResumableFileDownload dl = resumableFileDownload(
            bytesTransferred, totalSizeInBytes, fileLastModified, s3ObjectLastModified, s3ObjectEtag, request);
        return dl.copy(b -> b.completedParts(completedParts));
    }

    private static DownloadFileRequest downloadRequest(Path path, GetObjectRequest request) {
        return DownloadFileRequest.builder()
                                  .getObjectRequest(request)
                                  .destination(path)
                                  .build();
    }

    private static final String SERIALIZED_DOWNLOAD_OBJECT = "{\"formatVersion\":1,"
                                                             + "\"bytesTransferred\":1000,\"fileLastModified\":1646734530.000,"
                                                             + "\"totalSizeInBytes\":5000,\"s3ObjectLastModified\":1646900460"
                                                             + ".000,\"s3ObjectEtag\":\"acbd18db4cc2f85cedef654fccc4a4d8\","
                                                             + "\"downloadFileRequest\":{\"destination\":\"test/request\","
                                                             + "\"getObjectRequest\":{\"Bucket\":\"BUCKET\","
                                                             + "\"If-Modified-Since\":1577880630.000,\"Key\":\"KEY\","
                                                             + "\"x-amz-request-payer\":\"requester\",\"partNumber\":1,"
                                                             + "\"x-amz-checksum-mode\":\"ENABLED\"}},\"completedParts\":[]}";



    private static final String SERIALIZED_DOWNLOAD_OBJECT_WITH_COMPLETED_PARTS =
        "{\"formatVersion\":1,\"bytesTransferred\":1000,"
        + "\"fileLastModified\":1646734530.000,"
        + "\"totalSizeInBytes\":5000,\"s3ObjectLastModified\":1646900460"
        + ".000,\"s3ObjectEtag\":\"acbd18db4cc2f85cedef654fccc4a4d8\","
        + "\"downloadFileRequest\":{\"destination\":\"test/request\","
        + "\"getObjectRequest\":{\"Bucket\":\"BUCKET\","
        + "\"If-Modified-Since\":1577880630.000,\"Key\":\"KEY\","
        + "\"x-amz-request-payer\":\"requester\",\"partNumber\":1,"
        + "\"x-amz-checksum-mode\":\"ENABLED\"}},\"completedParts\":[1,2,3]}";

    @Test
    void serialize_withSseCustomerKey_doesNotPersistKey() {
        ResumableFileDownload resumable = sseCustomerDownload(SSE_CUSTOMER_KEY);

        String serialized = new String(ResumableFileDownloadSerializer.toJson(resumable), StandardCharsets.UTF_8);

        assertThat(serialized).doesNotContain(SSE_CUSTOMER_KEY)
                              .doesNotContain("\"x-amz-server-side-encryption-customer-key\"")
                              .contains("\"x-amz-server-side-encryption-customer-algorithm\":\"AES256\"")
                              .contains("\"x-amz-server-side-encryption-customer-key-MD5\":\"" + SSE_CUSTOMER_KEY_MD5 + "\"");

        ResumableFileDownload deserialized =
            ResumableFileDownloadSerializer.fromJson(serialized.getBytes(StandardCharsets.UTF_8));
        assertThat(deserialized).isEqualTo(sseCustomerDownload(null));
    }

    @Test
    void deserialize_legacyTokenWithSseCustomerKey_restoresKey() {
        ResumableFileDownload deserialized =
            ResumableFileDownloadSerializer.fromJson(LEGACY_SSE_C_DOWNLOAD_OBJECT.getBytes(StandardCharsets.UTF_8));

        assertThat(deserialized).isEqualTo(sseCustomerDownload(SSE_CUSTOMER_KEY));
        assertThat(deserialized.downloadFileRequest().getObjectRequest().sseCustomerKey()).isEqualTo(SSE_CUSTOMER_KEY);
    }

    private static ResumableFileDownload sseCustomerDownload(String sseCustomerKey) {
        GetObjectRequest request = GetObjectRequest.builder()
                                                   .bucket("BUCKET")
                                                   .key("KEY")
                                                   .sseCustomerAlgorithm("AES256")
                                                   .sseCustomerKey(sseCustomerKey)
                                                   .sseCustomerKeyMD5(SSE_CUSTOMER_KEY_MD5)
                                                   .build();
        return ResumableFileDownload.builder()
                                    .downloadFileRequest(d -> d.destination(Paths.get("test/request")).getObjectRequest(request))
                                    .bytesTransferred(1000L)
                                    .fileLastModified(parseIso8601Date("2022-03-08T10:15:30Z"))
                                    .s3ObjectEtag(ETAG)
                                    .totalSizeInBytes(5000L)
                                    .s3ObjectLastModified(parseIso8601Date("2022-03-10T08:21:00Z"))
                                    .build();
    }

    private static final String SSE_CUSTOMER_KEY = "QEFCQ0RFRkdISUpLTE1OT1BRUlNUVVZXWFlaW1xdXl8=";
    private static final String SSE_CUSTOMER_KEY_MD5 = "bWQ1LW9mLXRoZS1rZXk=";

    private static final String LEGACY_SSE_C_DOWNLOAD_OBJECT =
        "{\"bytesTransferred\":1000,\"fileLastModified\":1646734530.000,\"totalSizeInBytes\":5000,"
        + "\"s3ObjectLastModified\":1646900460.000,\"s3ObjectEtag\":\"acbd18db4cc2f85cedef654fccc4a4d8\","
        + "\"downloadFileRequest\":{\"destination\":\"test/request\",\"getObjectRequest\":{\"Bucket\":\"BUCKET\","
        + "\"Key\":\"KEY\",\"x-amz-server-side-encryption-customer-algorithm\":\"AES256\","
        + "\"x-amz-server-side-encryption-customer-key\":\"" + SSE_CUSTOMER_KEY + "\","
        + "\"x-amz-server-side-encryption-customer-key-MD5\":\"" + SSE_CUSTOMER_KEY_MD5 + "\"}},\"completedParts\":[]}";
}
