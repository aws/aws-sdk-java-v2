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

package software.amazon.awssdk.v2migration;

import static software.amazon.awssdk.v2migration.internal.utils.NamingUtils.transformMethodName;
import static software.amazon.awssdk.v2migration.internal.utils.S3TransformUtils.V2_S3_MODEL_PKG;
import static software.amazon.awssdk.v2migration.internal.utils.S3TransformUtils.V2_TM_CLIENT;
import static software.amazon.awssdk.v2migration.internal.utils.S3TransformUtils.V2_TM_MODEL_PKG;
import static software.amazon.awssdk.v2migration.internal.utils.S3TransformUtils.v2TmMethodMatcher;
import static software.amazon.awssdk.v2migration.internal.utils.S3TransformUtils.v2TransferProgressMethodMatcher;
import static software.amazon.awssdk.v2migration.internal.utils.SdkTypeUtils.isAssignableTo;

import java.util.regex.Pattern;
import org.openrewrite.ExecutionContext;
import org.openrewrite.Recipe;
import org.openrewrite.TreeVisitor;
import org.openrewrite.java.AddImport;
import org.openrewrite.java.JavaTemplate;
import org.openrewrite.java.JavaVisitor;
import org.openrewrite.java.MethodMatcher;
import org.openrewrite.java.tree.Expression;
import org.openrewrite.java.tree.J;
import org.openrewrite.java.tree.JavaType;
import software.amazon.awssdk.annotations.SdkInternalApi;

@SdkInternalApi
public class TransferManagerMethodsToV2 extends Recipe {

    private static final MethodMatcher DOWNLOAD_BUCKET_KEY_FILE = v2TmMethodMatcher("download(String, String, java.io.File)");
    private static final MethodMatcher DOWNLOAD_BUCKET_KEY_FILE_TIMEOUT =
        v2TmMethodMatcher("download(String, String, java.io.File, long)");
    private static final MethodMatcher DOWNLOAD_REQUEST_FILE =
        v2TmMethodMatcher(String.format("download(%sGetObjectRequest, java.io.File)", V2_S3_MODEL_PKG));
    private static final MethodMatcher DOWNLOAD_REQUEST_FILE_TIMEOUT =
        v2TmMethodMatcher(String.format("download(%sGetObjectRequest, java.io.File, long)", V2_S3_MODEL_PKG));

    private static final MethodMatcher UPLOAD_BUCKET_KEY_FILE = v2TmMethodMatcher("upload(String, String, java.io.File)");

    private static final MethodMatcher COPY_REQUEST =
        v2TmMethodMatcher(String.format("copy(%sCopyObjectRequest)", V2_S3_MODEL_PKG));
    private static final MethodMatcher COPY_BUCKET_KEY =
        v2TmMethodMatcher("copy(String, String, String, String)");

    private static final MethodMatcher DOWNLOAD_DIR = v2TmMethodMatcher("downloadDirectory(String, String, java.io.File)");

    private static final MethodMatcher UPLOAD_DIR = v2TmMethodMatcher("uploadDirectory(String, String, java.io.File, boolean)");

    private static final MethodMatcher GET_BYTES_TRANSFERRED = v2TransferProgressMethodMatcher("getBytesTransferred()");
    private static final MethodMatcher GET_TOTAL_BYTES_TO_TRANSFER = v2TransferProgressMethodMatcher("getTotalBytesToTransfer()");
    private static final MethodMatcher GET_PERCENT_TRANSFERRED = v2TransferProgressMethodMatcher("getPercentTransferred()");

    private static final Pattern S3_TM_CREDENTIAL = Pattern.compile(V2_TM_CLIENT);
    private static final Pattern V2_AWS_CREDENTIALS = Pattern.compile("software.amazon.awssdk.auth.credentials.AwsCredentials");
    private static final Pattern V2_CREDENTIAL_PROVIDER = Pattern.compile("software.amazon.awssdk.auth.credentials"
                                                                          + ".AwsCredentialsProvider");

    @Override
    public String getDisplayName() {
        return "Transfer Manager Methods to V2";
    }

    @Override
    public String getDescription() {
        return "Transfer Manager Methods to V2";
    }

    @Override
    public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new Visitor();
    }

    private static final class Visitor extends JavaVisitor<ExecutionContext> {

        @Override
        public J visitMethodInvocation(J.MethodInvocation method, ExecutionContext executionContext) {

            if (DOWNLOAD_BUCKET_KEY_FILE.matches(method, false)) {
                method = transformDownloadWithBucketKeyFile(method);
                return super.visitMethodInvocation(method, executionContext);
            }
            if (DOWNLOAD_BUCKET_KEY_FILE_TIMEOUT.matches(method, false)) {
                method = transformDownloadWithBucketKeyFileTimeout(method);
                return super.visitMethodInvocation(method, executionContext);
            }
            if (DOWNLOAD_REQUEST_FILE.matches(method, false)) {
                method = transformDownloadWithRequestFile(method);
                return super.visitMethodInvocation(method, executionContext);
            }
            if (DOWNLOAD_REQUEST_FILE_TIMEOUT.matches(method, false)) {
                method = transformDownloadWithRequestFileTimeout(method);
                return super.visitMethodInvocation(method, executionContext);
            }
            if (COPY_REQUEST.matches(method, false)) {
                method = transformCopyWithRequest(method);
                return super.visitMethodInvocation(method, executionContext);
            }
            if (COPY_BUCKET_KEY.matches(method, false)) {
                method = transformCopyWithBucketKey(method);
                return super.visitMethodInvocation(method, executionContext);
            }
            if (UPLOAD_BUCKET_KEY_FILE.matches(method, false)) {
                method = transformUploadWithBucketKeyFile(method);
                return super.visitMethodInvocation(method, executionContext);
            }
            if (DOWNLOAD_DIR.matches(method, false)) {
                method = transformDownloadDirectory(method);
                return super.visitMethodInvocation(method, executionContext);
            }
            if (UPLOAD_DIR.matches(method, false)) {
                method = transformUploadDirectory(method);
                return super.visitMethodInvocation(method, executionContext);
            }
            if (GET_BYTES_TRANSFERRED.matches(method, false)) {
                String newMethodName = "snapshot().transferredBytes()";
                method = transformMethodName(method, newMethodName, getCursor());
                return super.visitMethodInvocation(method, executionContext);
            }
            if (GET_TOTAL_BYTES_TO_TRANSFER.matches(method, false)) {
                String newMethodName = "snapshot().totalBytes()";
                method = transformMethodName(method, newMethodName, getCursor());
                return super.visitMethodInvocation(method, executionContext);
            }
            if (GET_PERCENT_TRANSFERRED.matches(method, false)) {
                String newMethodName = "snapshot().ratioTransferred()";
                method = transformMethodName(method, newMethodName, getCursor());
                return super.visitMethodInvocation(method, executionContext);
            }

            return super.visitMethodInvocation(method, executionContext);
        }

        @Override
        public J visitNewClass(J.NewClass newClass, ExecutionContext executionContext) {
            JavaType type = newClass.getType();
            if (!(type instanceof JavaType.FullyQualified)) {
                return newClass;
            }

            if (isAssignableTo(S3_TM_CREDENTIAL, type) &&
                newClass.getArguments().size() == 1 &&
                newClass.getArguments().get(0).getType() != null) {
                Expression arg = newClass.getArguments().get(0);
                if (isAssignableTo(V2_AWS_CREDENTIALS, arg.getType())) {
                    addS3AsyncClientImport();
                    addStaticCredentialsProviderImport();

                    return JavaTemplate
                        .builder("S3TransferManager.builder()" +
                                 ".s3Client(S3AsyncClient.builder()" +
                                 ".credentialsProvider(StaticCredentialsProvider.create(#{any()}))" +
                                 ".build())" +
                                 ".build()")
                        .build()
                        .apply(getCursor(), newClass.getCoordinates().replace(), arg);
                }
                if (isAssignableTo(V2_CREDENTIAL_PROVIDER, arg.getType())) {
                    addS3AsyncClientImport();

                    return JavaTemplate
                        .builder("S3TransferManager.builder()" +
                                 ".s3Client(S3AsyncClient.builder()" +
                                 ".credentialsProvider(#{any()})" +
                                 ".build())" +
                                 ".build()")
                        .build()
                        .apply(getCursor(), newClass.getCoordinates().replace(), arg);
                }
            }

            return super.visitNewClass(newClass, executionContext);
        }

        private J.MethodInvocation transformDownloadDirectory(J.MethodInvocation method) {
            String v2Method = "#{any()}.downloadDirectory(DownloadDirectoryRequest.builder()"
                              + ".bucket(#{any()}).listObjectsV2RequestTransformer(builder -> builder.prefix(#{any()}))"
                              + ".destination(#{any()}.toPath()).build())";

            method = JavaTemplate.builder(v2Method).build()
                                 .apply(getCursor(), method.getCoordinates().replace(), method.getSelect(),
                                        method.getArguments().get(0), method.getArguments().get(1),
                                        method.getArguments().get(2));

            addTmImport("DownloadDirectoryRequest");
            return method;
        }

        private J.MethodInvocation transformUploadDirectory(J.MethodInvocation method) {
            String v2Method = "#{any()}.uploadDirectory(UploadDirectoryRequest.builder()"
                              + ".bucket(#{any()}).s3Prefix(#{any()}).source(#{any()}.toPath())"
                              + ".maxDepth(#{any()} ? Integer.MAX_VALUE : 1).build())";

            method = JavaTemplate.builder(v2Method).build()
                                 .apply(getCursor(), method.getCoordinates().replace(), method.getSelect(),
                                        method.getArguments().get(0), method.getArguments().get(1),
                                        method.getArguments().get(2), method.getArguments().get(3));

            addTmImport("UploadDirectoryRequest");
            return method;
        }

        private J.MethodInvocation transformUploadWithBucketKeyFile(J.MethodInvocation method) {
            String v2Method = "#{any()}.uploadFile(UploadFileRequest.builder()"
                              + ".putObjectRequest(PutObjectRequest.builder().bucket(#{any()}).key(#{any()}).build())"
                              + ".source(#{any()}).build())";

            method = JavaTemplate.builder(v2Method).build()
                                 .apply(getCursor(), method.getCoordinates().replace(), method.getSelect(),
                                        method.getArguments().get(0), method.getArguments().get(1),
                                        method.getArguments().get(2));

            addTmImport("UploadFileRequest");
            addS3Import("PutObjectRequest");
            return method;
        }

        private J.MethodInvocation transformCopyWithRequest(J.MethodInvocation method) {
            String v2Method = "#{any()}.copy(CopyRequest.builder().copyObjectRequest(#{any()}).build())";

            method = JavaTemplate.builder(v2Method).build()
                                 .apply(getCursor(), method.getCoordinates().replace(), method.getSelect(),
                                        method.getArguments().get(0));

            addTmImport("CopyRequest");
            return method;
        }

        private J.MethodInvocation transformCopyWithBucketKey(J.MethodInvocation method) {
            String v2Method = "#{any()}.copy(CopyRequest.builder()"
                              + ".copyObjectRequest(CopyObjectRequest.builder().sourceBucket(#{any()}).sourceKey(#{any()})"
                              + ".destinationBucket(#{any()}).destinationKey(#{any()}).build())"
                              + ".build())";

            method = JavaTemplate.builder(v2Method).build()
                                 .apply(getCursor(), method.getCoordinates().replace(), method.getSelect(),
                                        method.getArguments().get(0), method.getArguments().get(1),
                                        method.getArguments().get(2), method.getArguments().get(3));

            addTmImport("CopyRequest");
            addS3Import("CopyObjectRequest");
            return method;
        }

        private J.MethodInvocation transformDownloadWithRequestFile(J.MethodInvocation method) {
            String v2Method = "#{any()}.downloadFile(DownloadFileRequest.builder()"
                              + ".getObjectRequest(#{any()})"
                              + ".destination(#{any()}).build())";

            method = JavaTemplate.builder(v2Method).build()
                                 .apply(getCursor(), method.getCoordinates().replace(), method.getSelect(),
                                        method.getArguments().get(0), method.getArguments().get(1));

            addTmImport("DownloadFileRequest");
            return method;
        }

        private J.MethodInvocation transformDownloadWithRequestFileTimeout(J.MethodInvocation method) {
            String v2Method = "#{any()}.downloadFile(DownloadFileRequest.builder()"
                              + ".getObjectRequest(#{any()}.toBuilder().overrideConfiguration(#{any()}.overrideConfiguration()"
                              + ".get().toBuilder().apiCallTimeout(Duration.ofMillis(#{any()})).build()).build())"
                              + ".destination(#{any()}).build())";

            method = JavaTemplate.builder(v2Method).build()
                                 .apply(getCursor(), method.getCoordinates().replace(), method.getSelect(),
                                        method.getArguments().get(0), method.getArguments().get(0),
                                        method.getArguments().get(2), method.getArguments().get(1));

            addTmImport("DownloadFileRequest");
            return method;
        }

        private J.MethodInvocation transformDownloadWithBucketKeyFile(J.MethodInvocation method) {
            String v2Method = "#{any()}.downloadFile(DownloadFileRequest.builder()"
                              + ".getObjectRequest(GetObjectRequest.builder().bucket(#{any()}).key(#{any()}).build())"
                              + ".destination(#{any()}).build())";

            method = JavaTemplate.builder(v2Method).build()
                                 .apply(getCursor(), method.getCoordinates().replace(), method.getSelect(),
                                        method.getArguments().get(0), method.getArguments().get(1),
                                        method.getArguments().get(2));

            addTmImport("DownloadFileRequest");
            addS3Import("GetObjectRequest");
            return method;
        }

        private J.MethodInvocation transformDownloadWithBucketKeyFileTimeout(J.MethodInvocation method) {
            String v2Method = "#{any()}.downloadFile(DownloadFileRequest.builder()"
                              + ".getObjectRequest(GetObjectRequest.builder().bucket(#{any()}).key(#{any()})"
                              + ".overrideConfiguration(AwsRequestOverrideConfiguration.builder()"
                              + ".apiCallTimeout(Duration.ofMillis(#{any()})).build()).build())"
                              + ".destination(#{any()}).build())";

            method = JavaTemplate.builder(v2Method).build()
                                 .apply(getCursor(), method.getCoordinates().replace(), method.getSelect(),
                                        method.getArguments().get(0), method.getArguments().get(1),
                                        method.getArguments().get(3), method.getArguments().get(2));

            addTmImport("DownloadFileRequest");
            addS3Import("GetObjectRequest");
            addRequestOverrideConfigImport();
            addDurationImport();
            return method;
        }

        private void addTmImport(String pojoName) {
            String fqcn = V2_TM_MODEL_PKG + pojoName;
            doAfterVisit(new AddImport<>(fqcn, null, false));
        }

        private void addS3Import(String pojoName) {
            String fqcn = V2_S3_MODEL_PKG + pojoName;
            doAfterVisit(new AddImport<>(fqcn, null, false));
        }

        private void addDurationImport() {
            doAfterVisit(new AddImport<>("java.time.Duration", null, false));
        }

        private void addRequestOverrideConfigImport() {
            doAfterVisit(new AddImport<>("software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration", null, false));
        }

        private void addS3AsyncClientImport() {
            doAfterVisit(new AddImport<>("software.amazon.awssdk.services.s3.S3AsyncClient", null, false));
        }

        private void addStaticCredentialsProviderImport() {
            doAfterVisit(new AddImport<>("software.amazon.awssdk.auth.credentials.StaticCredentialsProvider", null, false));
        }
    }
}
