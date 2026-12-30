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

package software.amazon.awssdk.services.s3.internal.crt;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.SelectedAuthScheme;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.S3CrtAsyncClientBuilder;

/**
 * Verifies that the CRT-based client signs requests with SigV4A when the endpoint rules select it: Multi-Region Access
 * Points, and S3 on Outposts, which prefers SigV4A.
 */
@WireMockTest
class S3CrtMultiRegionAccessPointSigningWireMockTest {
    private static final String MRAP_ARN = "arn:aws:s3::123456789012:accesspoint/mfzwi23gnjvgw.mrap";
    private static final String OUTPOSTS_ACCESS_POINT_ARN =
        "arn:aws:s3-outposts:eu-west-1:123456789012:outpost:op-01234567890123456:accesspoint:reports";
    private static final String SIGV4A_ALGORITHM = "AWS4-ECDSA-P256-SHA256";
    private static final String SIGV4_ALGORITHM = "AWS4-HMAC-SHA256";
    private static final String KEY = "key";
    private static final String UPLOAD_ID = "upload-id";
    private static final long PART_SIZE = 5L * 1024 * 1024;

    private final AtomicReference<SelectedAuthScheme<?>> selectedAuthScheme = new AtomicReference<>();
    private S3AsyncClient s3;

    @BeforeEach
    void setup(WireMockRuntimeInfo wiremock) {
        // Endpoint rules ignore endpointOverride for MRAP ARNs, so redirect each request to WireMock instead.
        ExecutionInterceptor redirectToWireMock = new ExecutionInterceptor() {
            @Override
            public SdkHttpRequest modifyHttpRequest(Context.ModifyHttpRequest context, ExecutionAttributes attributes) {
                return context.httpRequest().toBuilder()
                              .protocol("http")
                              .host("localhost")
                              .port(wiremock.getHttpPort())
                              .build();
            }

            @Override
            public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes attributes) {
                selectedAuthScheme.set(attributes.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME));
            }
        };

        S3CrtAsyncClientBuilder builder = S3AsyncClient.crtBuilder();
        ((DefaultS3CrtAsyncClient.DefaultS3CrtClientBuilder) builder).addExecutionInterceptor(redirectToWireMock);
        s3 = builder.region(Region.EU_WEST_1)
                    .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("akid", "skid")))
                    .minimumPartSizeInBytes(PART_SIZE)
                    .thresholdInBytes(PART_SIZE)
                    .build();

        stubFor(get(anyUrl()).willReturn(aResponse().withStatus(206)
                                                    .withHeader("Content-Range", "bytes 0-0/1")
                                                    .withHeader("ETag", "\"etag\"")
                                                    .withBody("a")));
        stubFor(put(anyUrl()).willReturn(aResponse().withStatus(200).withHeader("ETag", "\"etag\"")));
        stubFor(post(urlPathEqualTo("/" + KEY)).withQueryParam("uploads", equalTo(""))
                                                .willReturn(aResponse().withStatus(200).withBody(
                                                    "<InitiateMultipartUploadResult><Bucket>bucket</Bucket><Key>" + KEY
                                                    + "</Key><UploadId>" + UPLOAD_ID + "</UploadId>"
                                                    + "</InitiateMultipartUploadResult>")));
        stubFor(post(urlPathEqualTo("/" + KEY)).withQueryParam("uploadId", equalTo(UPLOAD_ID))
                                                .willReturn(aResponse().withStatus(200).withBody(
                                                    "<CompleteMultipartUploadResult><Bucket>bucket</Bucket><Key>" + KEY
                                                    + "</Key><ETag>\"etag\"</ETag></CompleteMultipartUploadResult>")));
    }

    @AfterEach
    void tearDown() {
        s3.close();
    }

    @Test
    void getObject_whenBucketIsMultiRegionAccessPoint_shouldSignWithSigV4a() {
        s3.getObject(r -> r.bucket(MRAP_ARN).key(KEY).range("bytes=0-0"), AsyncResponseTransformer.toBytes()).join();

        assertAllSignedWithSigV4a("s3", 1);
    }

    @Test
    void getObject_whenBucketIsMultiRegionAccessPoint_shouldSelectCrtNoOpSigV4aSigner() {
        s3.getObject(r -> r.bucket(MRAP_ARN).key(KEY).range("bytes=0-0"), AsyncResponseTransformer.toBytes()).join();

        // The default SigV4A signer needs http-auth-aws-crt; the CRT client must not depend on it.
        assertThat(selectedAuthScheme.get().signer()).isSameAs(new CrtSigV4aNoOpAuthScheme().signer());
    }

    @Test
    void getObject_whenBucketIsOutpostsAccessPoint_shouldSignWithSigV4a() {
        s3.getObject(r -> r.bucket(OUTPOSTS_ACCESS_POINT_ARN).key(KEY).range("bytes=0-0"),
                     AsyncResponseTransformer.toBytes()).join();

        assertAllSignedWithSigV4a("s3-outposts", 1);
    }

    @Test
    void putObject_whenMultipartUploadToMultiRegionAccessPoint_shouldSignEveryRequestWithSigV4a() {
        byte[] body = new byte[(int) (2 * PART_SIZE + 1)];

        s3.putObject(r -> r.bucket(MRAP_ARN).key(KEY), AsyncRequestBody.fromBytes(body)).join();

        // CreateMultipartUpload, three UploadPart requests, CompleteMultipartUpload
        assertAllSignedWithSigV4a("s3", 5);
    }

    @Test
    void getObject_whenBucketIsNotMultiRegionAccessPoint_shouldSignWithSigV4ForSigningRegion() {
        s3.getObject(r -> r.bucket("bucket").key(KEY).range("bytes=0-0"), AsyncResponseTransformer.toBytes()).join();

        List<LoggedRequest> requests = findAll(anyRequestedFor(anyUrl()));
        assertThat(requests).hasSize(1);
        LoggedRequest request = requests.get(0);
        assertThat(request.getHeader("Authorization")).startsWith(SIGV4_ALGORITHM + " Credential=akid/")
                                                      .containsPattern("/\\d{8}/eu-west-1/s3/aws4_request");
        assertThat(request.containsHeader("X-Amz-Region-Set")).isFalse();
    }

    private static void assertAllSignedWithSigV4a(String signingName, int expectedRequests) {
        List<LoggedRequest> requests = findAll(anyRequestedFor(anyUrl()));
        assertThat(requests).hasSize(expectedRequests);
        for (LoggedRequest request : requests) {
            assertThat(request.getHeader("Authorization"))
                .as("%s %s", request.getMethod(), request.getUrl())
                .startsWith(SIGV4A_ALGORITHM + " Credential=akid/")
                .containsPattern("/\\d{8}/" + signingName + "/aws4_request");
            assertThat(request.getHeader("X-Amz-Region-Set")).isEqualTo("*");
        }
    }
}
