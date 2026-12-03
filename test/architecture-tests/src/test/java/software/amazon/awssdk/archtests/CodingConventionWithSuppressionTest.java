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

package software.amazon.awssdk.archtests;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.library.freeze.FreezingArchRule.freeze;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.internal.async.RetryableSubAsyncRequestBody;
import software.amazon.awssdk.core.internal.http.pipeline.stages.MakeHttpRequestStage;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.metrics.publishers.emf.EmfMetricLoggingPublisher;
import software.amazon.awssdk.metrics.publishers.emf.internal.MetricEmfConverter;
import software.amazon.awssdk.services.s3.internal.multipart.CopyObjectHelper;
import software.amazon.awssdk.services.s3.internal.multipart.KnownContentLengthAsyncRequestBodySubscriber;
import software.amazon.awssdk.services.s3.internal.multipart.UnknownContentLengthAsyncRequestBodySubscriber;
import software.amazon.awssdk.utils.Logger;

/**
 * This test class diffs from {@link CodingConventionTest}; it doesn't use archunit annotations such as {@link ArchTest}
 *
 * <p>
 * This is useful when we want to add manual suppressions for generated code.
 */
public class CodingConventionWithSuppressionTest {

    private static final Set<Pattern> ALLOWED_WARN_LOG_SUPPRESSION = new HashSet<>(
        Arrays.asList(ArchUtils.classNameToPattern(EmfMetricLoggingPublisher.class),
                      ArchUtils.classNameToPattern(MetricEmfConverter.class),
                      ArchUtils.classNameToPattern(MakeHttpRequestStage.class),
                      ArchUtils.classNameToPattern("software.amazon.awssdk.services.s3.internal.crt.S3CrtResponseHandlerAdapter"),
                      ArchUtils.classNameToPattern(
                          "software.amazon.awssdk.services.s3.internal.crt.S3CrtBorrowedBufferResponseHandlerAdapter"),
                      ArchUtils.classNameToPattern(
                          "software.amazon.awssdk.services.s3.internal.crt.S3CrtBorrowedBufferInputStream"),
                      ArchUtils.classNameToPattern(
                          "software.amazon.awssdk.services.s3.internal.crt.CrtResponseFileResponseTransformer"),
                      ArchUtils.classNameToPattern("software.amazon.awssdk.http.crt.AwsCrtHttpClientBase"),
                      ArchUtils.classNameToPattern("software.amazon.awssdk.http.crt.internal.AwsCrtConfigurationUtils"),
                      ArchUtils.classNameToPattern("software.amazon.awssdk.crtcore.CrtConfigurationUtils"),
                      ArchUtils.classNameToPattern(
                          "software.amazon.awssdk.http.crt.internal.response.CrtResponseAdapter"),
                      ArchUtils.classNameToPattern(RetryableSubAsyncRequestBody.class),
                      ArchUtils.classNameToPattern(KnownContentLengthAsyncRequestBodySubscriber.class),
                      ArchUtils.classNameToPattern(UnknownContentLengthAsyncRequestBodySubscriber.class),
                      ArchUtils.classNameToPattern(
                          "software.amazon.awssdk.transfer.s3.internal.model.CrtFileDownload"),
                      ArchUtils.classNameToPattern(CopyObjectHelper.class),
                      ArchUtils.classNameToPattern("software.amazon.awssdk.core.internal.warmup.WarmUpDiscovery"),
                      ArchUtils.classNameToPattern("software.amazon.awssdk.core.internal.warmup.TargetedWarmUpInvoker"),
                      ArchUtils.classNameToPattern("software.amazon.awssdk.core.internal.retry.MaxAttemptsResolver"),
                      Pattern.compile(".*/software/amazon/awssdk/core/retry/RetryMode\\$Resolver\\.class"),
                      ArchUtils.classNameToPattern("software.amazon.awssdk.retries.internal.BaseRetryStrategy"),
                      ArchUtils.classNameToPattern("software.amazon.awssdk.mapper.dynamodb.ConversionSchemas"),
                      ArchUtils.classNameToPattern(
                          "software.amazon.awssdk.mapper.dynamodb.internal.marshallers.ObjectSetToStringSetMarshaller"),
                      ArchUtils.classWithInnerClassesToPattern(
                          "software.amazon.awssdk.mapper.dynamodb.StandardModelFactories")));

    private static final Set<Pattern> ALLOWED_ERROR_LOG_SUPPRESSION = new HashSet<>(
        Arrays.asList(
            ArchUtils.classNameToPattern(EmfMetricLoggingPublisher.class),
            ArchUtils.classNameToPattern("software.amazon.awssdk.http.crt.internal.CrtAsyncRequestExecutor"),
            ArchUtils.classWithInnerClassesToPattern(ResponseTransformer.class)));

    @Test
    void shouldNotAbuseWarnLog() {
        JavaClasses classes = new ClassFileImporter()
            .withImportOptions(Arrays.asList(
                location -> ALLOWED_WARN_LOG_SUPPRESSION.stream().noneMatch(location::matches),
                new ImportOption.Predefined.DoNotIncludeTests()))
            .importPackages("software.amazon.awssdk..");

        ArchRule rule =
            freeze(methods().that().areDeclaredIn(Logger.class).and()
                            .haveName("warn").should(new MethodBeingUsedByOthers(
                    "log.warn is detected")))
                .as("log.warn is detected. Review it with the team. If this is a valid case, add it"
                    + " to ALLOWED_WARN_LOG_SUPPRESSION allowlist");

        rule.check(classes);
    }

    @Test
    void shouldNotAbuseErrorLog() {
        JavaClasses classes = new ClassFileImporter()
            .withImportOptions(Arrays.asList(
                location -> ALLOWED_ERROR_LOG_SUPPRESSION.stream().noneMatch(location::matches),
                new ImportOption.Predefined.DoNotIncludeTests()))
            .importPackages("software.amazon.awssdk..");

        ArchRule rule =
            freeze(methods().that().areDeclaredIn(Logger.class).and()
                            .haveName("error").should(new MethodBeingUsedByOthers("log.error is detected")))
                .as("log.error is detected. Review it with the team. If this is a valid case, add it to "
                    + "ALLOWED_ERROR_LOG_SUPPRESSION allowlist");

        rule.check(classes);
    }

    private static final class MethodBeingUsedByOthers extends ArchCondition<JavaMethod> {
        public MethodBeingUsedByOthers(String description) {
            super(description);
        }

        @Override
        public void check(JavaMethod method, ConditionEvents events) {
            method.getCallsOfSelf().stream()
                  .forEach(call -> events.add(SimpleConditionEvent.violated(method, call.getDescription())));
        }
    }
}
