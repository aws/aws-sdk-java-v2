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

package software.amazon.awssdk.s3.mockserver.testarchive.functional.uploadStreams;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.s3.mockserver.client.ClientConfig;
import software.amazon.awssdk.s3.mockserver.client.ConfiguredClient;
import software.amazon.awssdk.s3.mockserver.client.HttpClient;
import software.amazon.awssdk.s3.mockserver.client.Payload;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature.AllAsync;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;
import software.amazon.awssdk.s3.mockserver.server.CapturedRequest;
import software.amazon.awssdk.s3.mockserver.server.S3RequestFilters;
import software.amazon.awssdk.s3.mockserver.server.helpers.AccessPointRegistry;
import software.amazon.awssdk.s3.mockserver.server.helpers.copy.CopyMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.GetMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.get.StoredObject;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuMockResponders;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.PutMpuVerifiers;
import software.amazon.awssdk.s3.mockserver.server.helpers.put.UploadedParts;
import software.amazon.awssdk.s3.mockserver.testarchive.S3TestBase;
import software.amazon.awssdk.s3.mockserver.testarchive.Sweep;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.CharacterClass;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.FutureWait;
import software.amazon.awssdk.s3.mockserver.testarchive.helpers.ObjectKeys;
import software.amazon.awssdk.services.s3.model.ChecksumAlgorithm;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListPartsRequest;
import software.amazon.awssdk.services.s3.model.ListPartsResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;

public class PutKeyRoundTripTest extends S3TestBase {

    private static final StoredObject OBJECT = StoredObject.singlePutCrc32(4096);
    private static final String COPY_SUFFIX = "-copy";
    private static final int LARGE = 9 * 1024 * 1024;
    private static final int PART = 1024;
    private static final String EXPECTED_BUCKET_OWNER = "111122223333";

    static Stream<Arguments> everyKeyButDoubleSlashOnEveryClient() {
        return Sweep.clients()
                .feature(HttpClientFeature.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(CharacterClass.dimension("key", CharacterClass.objectKeys().stream()
                        .filter(k -> !k.value().contains("//")).collect(Collectors.toList())))
                .arguments();
    }

    static Stream<Arguments> doubleSlashOnApacheClients() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.Apache.class, HttpClientFeature.Apache5.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .arguments();
    }

    static Stream<Arguments> doubleSlashOnOtherClients() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.UrlConnection.class, HttpClientFeature.AwsCrt.class,
                        HttpClientFeature.NettyNio.class, HttpClientFeature.AwsCrtAsync.class,
                        HttpClientFeature.CrtCreate.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .arguments();
    }

    static Stream<Arguments> refusedKeysOnOtherClients() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.Apache.class, HttpClientFeature.Apache5.class,
                        HttpClientFeature.AwsCrt.class, HttpClientFeature.NettyNio.class,
                        HttpClientFeature.AwsCrtAsync.class, HttpClientFeature.CrtCreate.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(CharacterClass.dimension("key", CharacterClass.refusedObjectKeys()))
                .arguments();
    }

    static Stream<Arguments> echoedKeysOnMultipartClients() {
        return Sweep.clients()
                .group(HttpClientFeature.class, AllAsync.class)
                .feature(MultipartFeature.class, MultipartFeature.EnabledDefault.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(CharacterClass.dimension("key", echoedKeys()))
                .arguments();
    }

    static Stream<Arguments> echoedKeysOnEveryClient() {
        return Sweep.clients()
                .feature(HttpClientFeature.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .with(CharacterClass.dimension("key", echoedKeys()))
                .arguments();
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("everyKeyButDoubleSlashOnEveryClient")
    void putObject_keyOfEachClass_roundTripsThroughHeadGetCopyAndDelete(ClientConfig config, CharacterClass key) throws Exception {
        ConfiguredClient c = client(config);
        roundTrip(c, key.value(), false);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("doubleSlashOnApacheClients")
    void putObject_doubleSlashKeyOnApacheClients_sendsSecondSlashPercentEncoded(ClientConfig config) throws Exception {
        ConfiguredClient c = client(config);
        roundTrip(c, "a//b", true);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("doubleSlashOnOtherClients")
    void putObject_doubleSlashKeyOnOtherClients_sendsBothSlashes(ClientConfig config) throws Exception {
        ConfiguredClient c = client(config);
        roundTrip(c, "a//b", false);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("refusedKeysOnOtherClients")
    void putObject_keyHttpParsersRefuse_failsWithStatus400(ClientConfig config, CharacterClass key) throws Exception {
        ConfiguredClient c = client(config);
        PutMpuMockResponders.registerAll(mockServer());
        S3Exception put = serviceError(() -> put(c, key.value(), payload(PART)));
        assertThat(put.statusCode()).as("PutObject status").isEqualTo(400);
        S3Exception get = serviceError(() -> get(c, key.value()));
        assertThat(get.statusCode()).as("GetObject status").isEqualTo(400);
        assertThat(mockServer().requestCount()).as(() -> "no request reached the responders: " + mockServer().requests())
                .isEqualTo(0);
    }

    private static S3Exception serviceError(ThrowingCallable action) {
        Throwable thrown = expectThrows(Throwable.class, action);
        Throwable cause = thrown instanceof ExecutionException ? thrown.getCause() : thrown;
        assertThat(cause).isInstanceOf(S3Exception.class);
        return (S3Exception) cause;
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("echoedKeysOnMultipartClients")
    void putObject_keyOfEachClassOnMultipartClients_sendsEveryMultipartRequestToTheKey(ClientConfig config, CharacterClass key) throws Exception {
        ConfiguredClient c = client(config);
        Payload payload = payload(LARGE);
        PutMpuMockResponders.registerAll(mockServer());
        FutureWait.await(c.asyncClient().putObject(b -> b.bucket(bucket()).key(key.value()).expectedBucketOwner(EXPECTED_BUCKET_OWNER),
                AsyncRequestBody.fromBytes(payload.toByteArray())));

        PutMpuVerifiers.awaitQuiescence(mockServer());
        for (CapturedRequest r : mockServer().requests()) {
            assertNamesKey(r, key.value(), false);
        }
        PutMpuVerifiers.assertMultipartUpload(mockServer(), payload);
    }

    @ParameterizedTest(name = Sweep.ROW)
    @MethodSource("echoedKeysOnEveryClient")
    void createMultipartUpload_keyOfEachClass_readsTheKeyBackFromEveryResult(ClientConfig config, CharacterClass key) throws Exception {
        ConfiguredClient c = client(config);
        Payload part = payload(PART);
        PutMpuMockResponders.registerListParts(mockServer(), UploadedParts.of(part, PART, 1));
        PutMpuMockResponders.registerAll(mockServer());
        String k = key.value();

        CreateMultipartUploadRequest create = CreateMultipartUploadRequest.builder().bucket(bucket()).key(k)
                .expectedBucketOwner(EXPECTED_BUCKET_OWNER).checksumAlgorithm(ChecksumAlgorithm.CRC32).build();
        CreateMultipartUploadResponse created = c.asyncClient() == null ? c.client().createMultipartUpload(create)
                : FutureWait.await(c.asyncClient().createMultipartUpload(create));
        assertThat(CharacterClass.escaped(created.key())).as("CreateMultipartUpload key").isEqualTo(CharacterClass.escaped(k));

        UploadPartRequest upload = UploadPartRequest.builder().bucket(bucket()).key(k).uploadId(created.uploadId())
                .expectedBucketOwner(EXPECTED_BUCKET_OWNER).partNumber(1).checksumAlgorithm(ChecksumAlgorithm.CRC32).build();
        UploadPartResponse uploaded = c.asyncClient() == null
                ? c.client().uploadPart(upload, RequestBody.fromBytes(part.toByteArray()))
                : FutureWait.await(c.asyncClient().uploadPart(upload, AsyncRequestBody.fromBytes(part.toByteArray())));

        ListPartsRequest list = ListPartsRequest.builder().bucket(bucket()).key(k).uploadId(created.uploadId())
                .expectedBucketOwner(EXPECTED_BUCKET_OWNER).build();
        ListPartsResponse listed = c.asyncClient() == null ? c.client().listParts(list)
                : FutureWait.await(c.asyncClient().listParts(list));
        assertThat(CharacterClass.escaped(listed.key())).as("ListParts key").isEqualTo(CharacterClass.escaped(k));

        CompleteMultipartUploadRequest complete = CompleteMultipartUploadRequest.builder().bucket(bucket()).key(k)
                .uploadId(created.uploadId()).expectedBucketOwner(EXPECTED_BUCKET_OWNER)
                .multipartUpload(m -> m.parts(CompletedPart.builder().partNumber(1).eTag(uploaded.eTag())
                        .checksumCRC32(uploaded.checksumCRC32()).build()))
                .build();
        CompleteMultipartUploadResponse completed = c.asyncClient() == null
                ? c.client().completeMultipartUpload(complete)
                : FutureWait.await(c.asyncClient().completeMultipartUpload(complete));
        assertThat(CharacterClass.escaped(completed.key())).as("CompleteMultipartUpload key")
                .isEqualTo(CharacterClass.escaped(k));

        if (sendsAfterReturning(c)) {
            awaitWireQuiescence();
        }
        List<CapturedRequest> requests = mockServer().requests();
        boolean secondSlashEncoded = secondSlashEncoded(config);
        for (CapturedRequest r : requests) {
            assertNamesKey(r, k, secondSlashEncoded);
        }
        CapturedRequest completeRequest = mockServer().requestsMatching(S3RequestFilters.completeMultipartUpload()).get(0);
        String host = completeRequest.headers().get("Host").get(0).replaceFirst(":\\d+$", "");
        assertThat(completed.location()).as("CompleteMultipartUpload Location")
                .isEqualTo("https://" + host + "/" + formEncoded(k));
        assertTotalRequests(4);
    }

    private static List<CharacterClass> echoedKeys() {
        return CharacterClass.objectKeys().stream()
                .filter(k -> PutMpuMockResponders.echoesKey(k.value()))
                .collect(Collectors.toList());
    }

    private void roundTrip(ConfiguredClient c, String key, boolean secondSlashEncoded) throws Exception {
        String copyKey = key + COPY_SUFFIX;
        GetMockResponders.register(mockServer(), key, OBJECT);
        CopyMockResponders.register(mockServer(), key, OBJECT, copyKey);
        PutMpuMockResponders.registerDeleteObject(mockServer(), AccessPointRegistry.EMPTY);
        PutMpuMockResponders.uploadResponders(false).forEach(mockServer()::enqueueResponder);

        put(c, key, payload(PART));
        HeadObjectResponse head = head(c, key);
        assertThat(head.contentLength()).as("HeadObject contentLength").isEqualTo((long) OBJECT.size());
        ResponseBytes<GetObjectResponse> read = get(c, key);
        assertThat(read.asByteArray()).as("GetObject bytes").isEqualTo(OBJECT.payload().toByteArray());
        copy(c, key, copyKey);
        delete(c, key);

        if (sendsAfterReturning(c)) {
            awaitWireQuiescence();
        }
        List<CapturedRequest> requests = mockServer().requests();
        for (CapturedRequest r : requests) {
            if (S3RequestFilters.copyObject().test(r)) {
                assertNamesKey(r, copyKey, secondSlashEncoded);
                assertThat(CharacterClass.escaped(ObjectKeys.copySource(r))).as("x-amz-copy-source, decoded")
                        .isEqualTo(CharacterClass.escaped(bucket() + "/" + key));
            } else {
                assertNamesKey(r, key, secondSlashEncoded);
            }
        }
        assertThat(mockServer().requestsMatching(S3RequestFilters.simplePut())).as("one PutObject").hasSize(1);
        assertThat(mockServer().requestsMatching(S3RequestFilters.copyObject())).as("one CopyObject").hasSize(1);
        assertThat(mockServer().requestsMatching(r -> "DELETE".equals(r.method()))).as("one DeleteObject")
                .hasSize(1);
        assertTotalRequests(requests.size());
    }

    private static boolean secondSlashEncoded(ClientConfig config) {
        HttpClient.Type type = config.value(HttpClientFeature.class);
        return type == HttpClient.Type.APACHE || type == HttpClient.Type.APACHE5;
    }

    private static void assertNamesKey(CapturedRequest request, String key, boolean secondSlashEncoded) {
        assertThat(request.path()).as(() -> request.method() + " " + request.queryParameters().keySet() + " path")
                .isEqualTo(ObjectKeys.encodedPath(key, secondSlashEncoded));
        assertThat(CharacterClass.escaped(ObjectKeys.requestKey(request))).as(() -> request.method() + " key, decoded")
                .isEqualTo(CharacterClass.escaped(key));
    }

    private void put(ConfiguredClient c, String key, Payload payload) throws Exception {
        PutObjectRequest request = PutObjectRequest.builder().bucket(bucket()).key(key)
                .expectedBucketOwner(EXPECTED_BUCKET_OWNER).build();
        if (c.asyncClient() == null) {
            c.client().putObject(request, RequestBody.fromBytes(payload.toByteArray()));
        } else {
            FutureWait.await(c.asyncClient().putObject(request, AsyncRequestBody.fromBytes(payload.toByteArray())));
        }
    }

    private HeadObjectResponse head(ConfiguredClient c, String key) throws Exception {
        HeadObjectRequest request = HeadObjectRequest.builder().bucket(bucket()).key(key)
                .expectedBucketOwner(EXPECTED_BUCKET_OWNER).build();
        return c.asyncClient() == null ? c.client().headObject(request)
                : FutureWait.await(c.asyncClient().headObject(request));
    }

    private ResponseBytes<GetObjectResponse> get(ConfiguredClient c, String key) throws Exception {
        GetObjectRequest request = GetObjectRequest.builder().bucket(bucket()).key(key)
                .expectedBucketOwner(EXPECTED_BUCKET_OWNER).build();
        return c.asyncClient() == null ? c.client().getObjectAsBytes(request)
                : FutureWait.await(c.asyncClient().getObject(request, AsyncResponseTransformer.toBytes()));
    }

    private void copy(ConfiguredClient c, String source, String destination) throws Exception {
        CopyObjectRequest request = CopyObjectRequest.builder()
                .sourceBucket(bucket()).sourceKey(source)
                .destinationBucket(bucket()).destinationKey(destination)
                .expectedBucketOwner(EXPECTED_BUCKET_OWNER).expectedSourceBucketOwner(EXPECTED_BUCKET_OWNER)
                .build();
        if (c.asyncClient() == null) {
            c.client().copyObject(request);
        } else {
            FutureWait.await(c.asyncClient().copyObject(request));
        }
    }

    private void delete(ConfiguredClient c, String key) throws Exception {
        DeleteObjectRequest request = DeleteObjectRequest.builder().bucket(bucket()).key(key)
                .expectedBucketOwner(EXPECTED_BUCKET_OWNER).build();
        if (c.asyncClient() == null) {
            c.client().deleteObject(request);
        } else {
            FutureWait.await(c.asyncClient().deleteObject(request));
        }
    }

    private static String formEncoded(String key) {
        try {
            return URLEncoder.encode(key, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
