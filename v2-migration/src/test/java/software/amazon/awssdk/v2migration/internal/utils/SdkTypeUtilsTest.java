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

package software.amazon.awssdk.v2migration.internal.utils;

import static java.util.Collections.emptyList;
import static java.util.Collections.singletonList;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.amazonaws.services.dynamodbv2.datamodeling.DynamoDBMapper;
import com.amazonaws.services.dynamodbv2.document.spec.UpdateItemSpec;
import com.amazonaws.services.dynamodbv2.xspec.ExpressionSpecBuilder;
import com.amazonaws.services.elasticmapreduce.spi.EMRFSAnnotationProvider;
import com.amazonaws.services.elasticmapreduce.util.StepFactory;
import com.amazonaws.services.kinesisvideo.AmazonKinesisVideoPutMedia;
import com.amazonaws.services.lambda.invoke.LambdaInvokerFactory;
import com.amazonaws.services.s3.transfer.TransferManager;
import com.amazonaws.services.sns.message.SnsMessageManager;
import com.amazonaws.services.sqs.AmazonSQS;
import com.amazonaws.services.sqs.model.SendMessageRequest;
import com.amazonaws.services.stepfunctions.builder.StepFunctionBuilder;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openrewrite.java.tree.JavaType;
import org.openrewrite.java.tree.TypeUtils;
import software.amazon.awssdk.auth.credentials.EnvironmentVariableCredentialsProvider;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.SqsAsyncClientBuilder;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.SqsClientBuilder;
import software.amazon.awssdk.services.sqs.model.CreateQueueRequest;
import software.amazon.awssdk.services.sqs.model.ListMessageMoveTasksRequest;

public class SdkTypeUtilsTest {

    public static Stream<Arguments> isEligibleToConvertToBuilderTestCase() {
        return Stream.of(
            Arguments.of(SqsClient.class.getCanonicalName(), true),
            Arguments.of(ListMessageMoveTasksRequest.class.getCanonicalName(), true),
            Arguments.of(AmazonSQS.class.getCanonicalName(), false),
            Arguments.of(EnvironmentVariableCredentialsProvider.class.getCanonicalName(), false)
        );
    }

    public static Stream<Arguments> v2BuilderTestCase() {
        return Stream.of(
            Arguments.of(software.amazon.awssdk.services.sqs.model.SendMessageRequest.class.getCanonicalName(),
                         software.amazon.awssdk.services.sqs.model.SendMessageRequest.Builder.class.getCanonicalName()),
            Arguments.of(SqsClient.class.getCanonicalName(),
                         SqsClientBuilder.class.getCanonicalName())
        );
    }

    public static Stream<Arguments> isV2ClientFromClientBuilderClassTestCase() {
        return Stream.of(
            Arguments.of(SqsAsyncClient.class.getCanonicalName(), true),
            Arguments.of(CreateQueueRequest.class.getCanonicalName(), false),
            Arguments.of(SqsClient.class.getCanonicalName(), true)
        );
    }

    public static Stream<Arguments> isV2ClientFromClientBuilderBuilderTestCase() {
        return Stream.of(
            Arguments.of(SqsAsyncClient.class.getCanonicalName(), false),
            Arguments.of(CreateQueueRequest.class.getCanonicalName(), false),
            Arguments.of(SqsAsyncClientBuilder.class.getCanonicalName(), true)
        );
    }

    public static Stream<Arguments> isV2AsyncClientClassTestCase() {
        return Stream.of(
            Arguments.of(SqsAsyncClient.class.getCanonicalName(), true),
            Arguments.of(SqsClient.class.getCanonicalName(), false),
            Arguments.of(SqsAsyncClientBuilder.class.getCanonicalName(), false)
        );
    }

    public static Stream<Arguments> v2ClientFromClientBuilderTestCase() {
        return Stream.of(
            Arguments.of(SqsAsyncClientBuilder.class.getCanonicalName(),
                         SqsAsyncClient.class.getCanonicalName()),
            Arguments.of(SqsClientBuilder.class.getCanonicalName(),
                         SqsClient.class.getCanonicalName())
        );
    }

    @Test
    public void isAssignableTo_typeMatchesPattern_returnsTrue() {
        JavaType type = JavaType.buildType("com.example.Foo");
        assertThat(SdkTypeUtils.isAssignableTo(Pattern.compile("com\\.example\\.F.*"), type)).isTrue();
    }

    @Test
    public void isAssignableTo_supertypeMatchesPattern_returnsTrue() {
        JavaType.Class type = classType("com.example.Child", classType("com.example.Parent", null, emptyList()), emptyList());
        assertThat(SdkTypeUtils.isAssignableTo(Pattern.compile("com.example.Parent"), type)).isTrue();
    }

    @Test
    public void isAssignableTo_interfaceMatchesPattern_returnsTrue() {
        JavaType.Class type = classType("com.example.Impl", null, singletonList(classType("com.example.Api", null, emptyList())));
        assertThat(SdkTypeUtils.isAssignableTo(Pattern.compile("com.example.Api"), type)).isTrue();
    }

    @Test
    public void isAssignableTo_typeVariableBoundMatchesPattern_returnsTrue() {
        JavaType.GenericTypeVariable type = new JavaType.GenericTypeVariable(
            null, "T", JavaType.GenericTypeVariable.Variance.COVARIANT, singletonList(JavaType.buildType("com.example.Bound")));
        assertThat(SdkTypeUtils.isAssignableTo(Pattern.compile("com.example.Bound"), type)).isTrue();
    }

    @Test
    public void isAssignableTo_noTypeInHierarchyMatches_returnsFalse() {
        JavaType.Class type = classType("com.example.Child", classType("com.example.Parent", null, emptyList()), emptyList());
        assertThat(SdkTypeUtils.isAssignableTo(Pattern.compile("com.example.Other"), type)).isFalse();
    }

    @Test
    public void isAssignableTo_nullOrUnknownType_returnsFalse() {
        assertThat(SdkTypeUtils.isAssignableTo(Pattern.compile(".*"), null)).isFalse();
        assertThat(SdkTypeUtils.isAssignableTo(Pattern.compile("com.example.Foo"), JavaType.Unknown.getInstance())).isFalse();
    }

    private static JavaType.Class classType(String fqn, JavaType.FullyQualified supertype,
                                            List<JavaType.FullyQualified> interfaces) {
        return new JavaType.Class(null, 0L, fqn, JavaType.FullyQualified.Kind.Class, null, supertype, null, null,
                                  interfaces, null, null);
    }

    @Test
    public void isV1ModelClass_v1Request_returnsTrue() {
        JavaType sendMessage = JavaType.buildType(SendMessageRequest.class.getCanonicalName());
        assertThat(SdkTypeUtils.isV1ModelClass(sendMessage)).isTrue();
    }

    @Test
    public void isV1ModelClass_v2Request_returnsFalse() {
        JavaType sendMessage =
            JavaType.buildType(software.amazon.awssdk.services.sqs.model.SendMessageRequest.class.getCanonicalName());
        assertThat(SdkTypeUtils.isV1ModelClass(sendMessage)).isFalse();
    }

    @Test
    public void isV1ModelClass_v1ServiceClass_returnsFalse() {
        JavaType sqs = JavaType.buildType(AmazonSQS.class.getCanonicalName());
        assertThat(SdkTypeUtils.isV1ModelClass(sqs)).isFalse();
    }

    public static Stream<Arguments> isSupportedV1ClassParams() {
        return Stream.of(Arguments.of("v1ModelClass_shouldReturnTrue", SendMessageRequest.class.getCanonicalName(), true),
                         Arguments.of("v1ClientClass_shouldReturnTrue", AmazonSQS.class.getCanonicalName(), true),
                         Arguments.of("tmClass_shouldReturnFalse", TransferManager.class.getCanonicalName(), false),
                         Arguments.of("ddbMapper_shouldReturnFalse", DynamoDBMapper.class.getCanonicalName(), false),
                         Arguments.of("kinesisVideoPutMedia_shouldReturnFalse", AmazonKinesisVideoPutMedia.class.getCanonicalName(), false),
                         Arguments.of("snsMessageManager_shouldReturnFalse", SnsMessageManager.class.getCanonicalName(), false),
                         Arguments.of("ddbDocumentSpec_shouldReturnFalse", UpdateItemSpec.class.getCanonicalName(), false),
                         Arguments.of("ddbXspec_shouldReturnFalse", ExpressionSpecBuilder.class.getCanonicalName(), false),
                         Arguments.of("stepfunctionsBuilder_shouldReturnFalse", StepFunctionBuilder.class.getCanonicalName(), false),
                         Arguments.of("emrUtil_shouldReturnFalse", StepFactory.class.getCanonicalName(), false),
                         Arguments.of("emrSpi_shouldReturnFalse", EMRFSAnnotationProvider.class.getCanonicalName(), false),
                         Arguments.of("lambdaInvoke_shouldReturnFalse", LambdaInvokerFactory.class.getCanonicalName(), false),
                         Arguments.of("sesJavaMailTransport_shouldReturnFalse", "com.amazonaws.services.simpleemail.AWSJavaMailTransport", false),
                         Arguments.of("customSdk_shouldReturnFalse", "com.amazonaws.services.foobar.model.FooBarRequest", false),
                         Arguments.of("customSdk_shouldReturnFalse", "com.amazonaws.services.foobar.FooBarClient", false),
                         Arguments.of("s3PresignedUrlDownloadRequest_shouldReturnFalse", "com.amazonaws.services.s3.model.PresignedUrlDownloadRequest", false),
                         Arguments.of("s3PresignedUrlDownloadResult_shouldReturnFalse", "com.amazonaws.services.s3.model.PresignedUrlDownloadResult", false),
                         Arguments.of("s3PresignedUrlDownloadConfig_shouldReturnFalse", "com.amazonaws.services.s3.model.PresignedUrlDownloadConfig", false),
                         Arguments.of("s3PresignedUrlUploadRequest_shouldReturnFalse", "com.amazonaws.services.s3.model.PresignedUrlUploadRequest", false),
                         Arguments.of("s3PresignedUrlUploadResult_shouldReturnFalse", "com.amazonaws.services.s3.model.PresignedUrlUploadResult", false),
                         Arguments.of("lambdaRuntimeNonJavaSDK_shouldReturnFalse", "com.amazonaws.services.lambda.runtime.Context", false),
                         Arguments.of("kinesisClientNonJavaSDK_shouldReturnFalse", "com.amazonaws.services.kinesis.clientlibrary.lib.worker.Worker", false),
                         Arguments.of("kinesisProducerNonJavaSDK_shouldReturnFalse", "com.amazonaws.services.kinesis.producer.UserRecordResult", false)
                         );
    }


    @ParameterizedTest(name = "{index} - {0}")
    @MethodSource("isSupportedV1ClassParams")
    public void isSupportedV1Class(String description, String fqcn, boolean expected) {
        JavaType.FullyQualified type =
            TypeUtils.asFullyQualified(JavaType.buildType(fqcn));
        assertThat(SdkTypeUtils.isSupportedV1Class(type)).isEqualTo(expected);
    }

    @Test
    public void isV2ModelClass_v1ModelClass_returnsFalse() {
        JavaType sendMessage = JavaType.buildType(SendMessageRequest.class.getCanonicalName());
        assertThat(SdkTypeUtils.isV2ModelClass(sendMessage)).isFalse();
    }

    @Test
    public void isV2ModelClass_v2Request_returnsTrue() {
        JavaType sendMessage =
            JavaType.buildType(software.amazon.awssdk.services.sqs.model.SendMessageRequest.class.getCanonicalName());
        assertThat(SdkTypeUtils.isV2ModelClass(sendMessage)).isTrue();
    }

    @Test
    public void isV2ModelBuilder_v1Request_returnsFalse() {
        JavaType sendMessage = JavaType.buildType(SendMessageRequest.class.getCanonicalName());
        assertThat(SdkTypeUtils.isV2ModelBuilder(sendMessage)).isFalse();
    }

    @Test
    public void isV2ModelBuilder_v2Request_returnsFalse() {
        JavaType sendMessage =
            JavaType.buildType(software.amazon.awssdk.services.sqs.model.SendMessageRequest.class.getCanonicalName());
        assertThat(SdkTypeUtils.isV2ModelBuilder(sendMessage)).isFalse();
    }

    @Test
    public void v2ModelBuilder_typeIsNotV2_throws() {
        JavaType.FullyQualified v1Type =
            TypeUtils.asFullyQualified(JavaType.buildType(SendMessageRequest.class.getCanonicalName()));

        assertThatThrownBy(() -> SdkTypeUtils.v2Builder(v1Type))
            .isInstanceOf(IllegalArgumentException.class);

    }

    @ParameterizedTest
    @MethodSource("v2BuilderTestCase")
    public void v2Builder_convertsClassCorrectly(String fqcn, String expectedFqcn) {
        JavaType.FullyQualified sendMessageRequest =
            TypeUtils.asFullyQualified(JavaType.buildType(fqcn));

        assertThat(SdkTypeUtils.v2Builder(sendMessageRequest).getFullyQualifiedName())
            .isEqualTo(expectedFqcn);
    }

    @ParameterizedTest
    @MethodSource("v2ClientFromClientBuilderTestCase")
    public void v2ClientFromClientBuilder_convertsClassCorrectly(String fqcn, String expectedFqcn) {
        JavaType.FullyQualified clientBuilder =
            TypeUtils.asFullyQualified(JavaType.buildType(fqcn));

        assertThat(SdkTypeUtils.v2ClientFromClientBuilder(clientBuilder).getFullyQualifiedName())
            .isEqualTo(expectedFqcn);
    }

    @ParameterizedTest
    @MethodSource("isV2ClientFromClientBuilderBuilderTestCase")
    public void isV2ClientBuilderClass_v2ClientFromClientBuilderBuilderClass_returnsTrue() {
        JavaType sqs = JavaType.buildType(SqsClientBuilder.class.getCanonicalName());
        assertThat(SdkTypeUtils.isV2ClientBuilder(sqs)).isTrue();
    }

    @ParameterizedTest
    @MethodSource("isEligibleToConvertToBuilderTestCase")
    public void isEligibleToConvertToBuilder_shouldConvert(String fqcn, boolean expected) {
        JavaType.FullyQualified type =
            TypeUtils.asFullyQualified(JavaType.buildType(fqcn));
        assertThat(SdkTypeUtils.isEligibleToConvertToBuilder(type)).isEqualTo(expected);
    }

    @ParameterizedTest
    @MethodSource("isV2ClientFromClientBuilderClassTestCase")
    public void isV2ClientFromClientBuilderClass_shouldReturnCorrectly(String fqcn, boolean expected) {
        JavaType sqs = JavaType.buildType(fqcn);
        assertThat(SdkTypeUtils.isV2ClientClass(sqs)).isEqualTo(expected);
    }

    @ParameterizedTest
    @MethodSource("isV2AsyncClientClassTestCase")
    public void isV2AsyncClientClass_shouldReturnCorrectly(String fqcn, boolean expected) {
        JavaType sqs = JavaType.buildType(fqcn);
        assertThat(SdkTypeUtils.isV2AsyncClientClass(sqs)).isEqualTo(expected);
    }
}
