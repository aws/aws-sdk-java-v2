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

package software.amazon.awssdk.codegen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.codegen.emitters.JavaCodeFormatter;
import software.amazon.awssdk.codegen.emitters.UnusedImportRemover;
import software.amazon.awssdk.codegen.internal.Jackson;
import software.amazon.awssdk.codegen.model.config.customization.CustomizationConfig;
import software.amazon.awssdk.codegen.model.config.customization.UnderscoresInNameBehavior;
import software.amazon.awssdk.codegen.model.intermediate.IntermediateModel;
import software.amazon.awssdk.codegen.model.intermediate.ShapeModel;
import software.amazon.awssdk.codegen.model.rules.endpoints.EndpointTestSuiteModel;
import software.amazon.awssdk.codegen.model.service.Location;
import software.amazon.awssdk.codegen.model.service.ServiceModel;
import software.amazon.awssdk.codegen.poet.ClassSpec;
import software.amazon.awssdk.codegen.poet.ClientTestModels;
import software.amazon.awssdk.codegen.poet.PoetUtils;
import software.amazon.awssdk.codegen.poet.rules.EndpointProviderInterfaceSpec;
import software.amazon.awssdk.codegen.poet.rules.EndpointProviderTestSpec;
import software.amazon.awssdk.codegen.poet.rules.EndpointRulesClientTestSpec;
import software.amazon.awssdk.codegen.validation.ModelInvalidException;
import software.amazon.awssdk.codegen.validation.ModelValidator;
import software.amazon.awssdk.codegen.validation.ValidationErrorId;

public class CodeGeneratorTest {
    private static final String VALIDATION_REPORT_NAME = "validation-report.json";

    private Path outputDir;

    @BeforeEach
    void methodSetup() throws IOException {
        outputDir = Files.createTempDirectory(null);
    }

    @AfterEach
    void methodTeardown() throws IOException {
        deleteDirectory(outputDir);
    }

    @Test
    void build_cj2ModelsAndIntermediateModelSet_throws() {
        assertThatThrownBy(() -> CodeGenerator.builder()
                                              .models(C2jModels.builder().build())
                                              .intermediateModel(new IntermediateModel())
                                              .build())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Only one of");
    }

    @Test
    void execute_emitValidationReportIsFalse_doesNotEmitValidationReport() throws IOException {
        generateCodeFromC2jModels(ClientTestModels.awsJsonServiceC2jModels(), outputDir);
        assertThat(Files.exists(validationReportPath(outputDir))).isFalse();
    }

    @Test
    void execute_emitValidationReportIsTrue_emitsValidationReport() throws IOException {
        generateCodeFromC2jModels(ClientTestModels.awsJsonServiceC2jModels(), outputDir, true, null);
        assertThat(Files.exists(validationReportPath(outputDir))).isTrue();
    }

    @Test
    void execute_invokesModelValidators() {
        ModelValidator mockValidator = mock(ModelValidator.class);
        when(mockValidator.validateModels(any())).thenReturn(Collections.emptyList());

        generateCodeFromC2jModels(ClientTestModels.awsJsonServiceC2jModels(), outputDir, true,
                                  Collections.singletonList(mockValidator));

        verify(mockValidator).validateModels(any());
    }

    @Test
    void execute_conflictingUnderscoreConfigs_throwsValidationError() {
        CustomizationConfig config = CustomizationConfig.create();
        config.setAllowedUnderscoreNames(Collections.singletonList("foo_bar"));
        config.setUnderscoresInNameBehavior(UnderscoresInNameBehavior.ALLOW);

        C2jModels referenceModels = ClientTestModels.awsJsonServiceC2jModels();

        C2jModels modelsWithConflict = C2jModels.builder()
                 .customizationConfig(config)
                 .serviceModel(referenceModels.serviceModel())
                 .build();

        assertThatThrownBy(() -> generateCodeFromC2jModels(modelsWithConflict, outputDir))
            .isInstanceOf(RuntimeException.class)
            .hasMessageContaining("Validation failed");
    }

    @Test
    void execute_c2jModelsAndIntermediateModel_generateSameCode() throws IOException {
        Path c2jModelsOutputDir = outputDir.resolve("c2jModels");
        generateCodeFromC2jModels(ClientTestModels.awsJsonServiceC2jModels(), c2jModelsOutputDir, false, Collections.emptyList());

        Path intermediateModelOutputDir = outputDir.resolve("intermediate-model");
        generateCodeFromIntermediateModel(ClientTestModels.awsJsonServiceModels(), intermediateModelOutputDir);

        List<Path> c2jModels_generatedFiles = Files.walk(c2jModelsOutputDir)
                                                   .sorted()
                                                   .map(c2jModelsOutputDir::relativize)
                                                   .collect(Collectors.toList());

        List<Path> intermediateModels_generatedFiles = Files.walk(intermediateModelOutputDir)
                                                            .sorted()
                                                            .map(intermediateModelOutputDir::relativize)
                                                            .collect(Collectors.toList());

        assertThat(c2jModels_generatedFiles).isNotEmpty();

        // Ensure same exact set of files
        assertThat(c2jModels_generatedFiles).isEqualTo(intermediateModels_generatedFiles);

        // All files should be exactly the same
        for (Path generatedFile : c2jModels_generatedFiles) {
            Path c2jGenerated = c2jModelsOutputDir.resolve(generatedFile);
            Path intermediateGenerated = intermediateModelOutputDir.resolve(generatedFile);

            if (Files.isDirectory(c2jGenerated)) {
                assertThat(Files.isDirectory(intermediateGenerated)).isTrue();
            } else {
                assertThat(readToString(c2jGenerated)).isEqualTo(readToString(intermediateGenerated));
            }
        }
    }

    @Test
    void execute_endpointsTestReferencesUnknownOperationMember_throwsValidationError() throws IOException {
        ModelValidator mockValidator = mock(ModelValidator.class);
        when(mockValidator.validateModels(any())).thenReturn(Collections.emptyList());

        C2jModels referenceModels = ClientTestModels.awsJsonServiceC2jModels();

        C2jModels c2jModelsWithBadTest =
            C2jModels.builder()
                     .endpointTestSuiteModel(getBrokenEndpointTestSuiteModel())
                     .customizationConfig(referenceModels.customizationConfig())
                     .serviceModel(referenceModels.serviceModel())
                     .paginatorsModel(referenceModels.paginatorsModel())
                     .build();

        assertThatThrownBy(() -> generateCodeFromC2jModels(c2jModelsWithBadTest, outputDir, true,
                                                           Collections.singletonList(mockValidator)))
            .hasCauseInstanceOf(ModelInvalidException.class)
            .matches(e -> {
                ModelInvalidException exception = (ModelInvalidException) e.getCause();
                return exception.validationEntries().get(0).getErrorId() == ValidationErrorId.UNKNOWN_SHAPE_MEMBER;
            });
    }

    @Test
    void execute_uriLocationOnNonInputShape_isIgnored() throws IOException {
        C2jModels models = C2jModels.builder()
                                    .customizationConfig(CustomizationConfig.create())
                                    .serviceModel(getUriOnNonInputShapeServiceModel())
                                    .build();

        // Per the Smithy spec, httpLabel on non-input shapes has no meaning and is simply ignored.
        assertThatNoException().isThrownBy(
            () -> generateCodeFromC2jModels(models, outputDir, true, Collections.emptyList()));

        IntermediateModel intermediateModel = new IntermediateModelBuilder(models).build();

        ShapeModel inputShape = intermediateModel.getShapes().get("SomeOperationRequest");
        assertThat(inputShape.findMemberModelByC2jName("thingId").getHttp().getLocation()).isEqualTo(Location.URI);

        ShapeModel nestedShape = intermediateModel.getShapes().get("NestedOptions");
        assertThat(nestedShape.findMemberModelByC2jName("pageSize").getHttp().getLocation()).isNull();
        assertThat(nestedShape.findMemberModelByC2jName("pageSize").getHttp().isGreedy()).isFalse();
        assertThat(nestedShape.findMemberModelByC2jName("headerParam").getHttp().getLocation()).isNull();
        assertThat(nestedShape.findMemberModelByC2jName("queryParam").getHttp().getLocation()).isNull();
        assertThat(nestedShape.findMemberModelByC2jName("prefixHeaders").getHttp().getLocation()).isNull();

        ShapeModel sharedShape = intermediateModel.getShapes().get("SharedShapeOperationRequest");
        assertThat(sharedShape.findMemberModelByC2jName("sharedId").getHttp().getLocation()).isEqualTo(Location.URI);

        Path generatedNestedOptions = Files.walk(outputDir)
            .filter(p -> p.getFileName().toString().equals("NestedOptions.java"))
            .findFirst()
            .orElseThrow(() -> new AssertionError("NestedOptions.java not found in generated output"));
        String actual = new String(Files.readAllBytes(generatedNestedOptions), StandardCharsets.UTF_8);
        String expected = resourceAsString("expected-nested-options.java");
        assertThat(actual).isEqualTo(expected);
    }

    @Test
    void execute_operationHasNoRequestUri_throwsValidationError() throws IOException {
        C2jModels models = C2jModels.builder()
                                    .customizationConfig(CustomizationConfig.create())
                                    .serviceModel(getMissingRequestUriServiceModel())
                                    .build();

        assertThatThrownBy(() -> generateCodeFromC2jModels(models, outputDir, true, Collections.emptyList()))
            .isInstanceOf(ModelInvalidException.class)
            .matches(e -> ((ModelInvalidException) e).validationEntries().get(0).getErrorId()
                          == ValidationErrorId.REQUEST_URI_NOT_FOUND)
            .matches(e -> ((ModelInvalidException) e).validationEntries().get(0).getDetailMessage()
                          .equals("Operation referencing input shape 'OperationWithUriMappedParamRequest'"
                                  + " has no requestUri configured in its HTTP binding."));
    }

    @Test
    void execute_modelWithEndpointTests_writesTestSourcesWithoutFormattingAndMainSourcesFormatted() throws IOException {
        generateCodeFromIntermediateModel(ClientTestModels.queryServiceModels(), outputDir);

        IntermediateModel model = ClientTestModels.queryServiceModels();
        Path tests = outputDir.resolve("generated-test-sources").resolve("sdk-tests");
        Path sources = outputDir.resolve("generated-sources").resolve("sdk");
        List<ClassSpec> testSpecs = Arrays.asList(new EndpointProviderTestSpec(model), new EndpointRulesClientTestSpec(model));

        List<Path> expectedTestFiles = testSpecs.stream()
                                                .map(spec -> javaFilePath(tests, spec))
                                                .sorted()
                                                .collect(Collectors.toList());
        List<Path> actualTestFiles;
        try (Stream<Path> walk = Files.walk(tests)) {
            actualTestFiles = walk.filter(p -> p.getFileName().toString().endsWith(".java"))
                                  .sorted()
                                  .collect(Collectors.toList());
        }
        assertThat(actualTestFiles).isEqualTo(expectedTestFiles);

        JavaCodeFormatter formatter = new JavaCodeFormatter();
        for (ClassSpec spec : testSpecs) {
            String unformatted = new UnusedImportRemover().apply(rawGeneratedSource(model, spec));
            String written = readToString(javaFilePath(tests, spec));
            assertThat(written).isEqualTo(unformatted);
            assertThat(written).isNotEqualTo(formatter.apply(unformatted));
        }

        ClassSpec mainSpec = new EndpointProviderInterfaceSpec(model);
        String formatted = formatter.apply(new UnusedImportRemover().apply(rawGeneratedSource(model, mainSpec)));
        assertThat(readToString(javaFilePath(sources, mainSpec))).isEqualTo(formatted);
    }

    /**
     * The source that {@link software.amazon.awssdk.codegen.emitters.PoetGeneratorTask} passes to its code transformers.
     */
    private static String rawGeneratedSource(IntermediateModel model, ClassSpec spec) {
        return model.getFileHeader() + "\n" + PoetUtils.buildJavaFile(spec).toString();
    }

    private static Path javaFilePath(Path root, ClassSpec spec) {
        return root.resolve(spec.className().packageName().replace('.', '/'))
                   .resolve(spec.className().simpleName() + ".java");
    }

    private void generateCodeFromC2jModels(C2jModels c2jModels, Path outputDir) {
        generateCodeFromC2jModels(c2jModels, outputDir, false, null);
    }

    private void generateCodeFromC2jModels(C2jModels c2jModels, Path outputDir,
                                           boolean emitValidationReport,
                                           List<ModelValidator> modelValidators) {
        Path sources = outputDir.resolve("generated-sources").resolve("sdk");
        Path resources = outputDir.resolve("generated-resources").resolve("sdk-resources");
        Path tests = outputDir.resolve("generated-test-sources").resolve("sdk-tests");

        CodeGenerator.builder()
                     .models(c2jModels)
                     .sourcesDirectory(sources.toAbsolutePath().toString())
                     .resourcesDirectory(resources.toAbsolutePath().toString())
                     .testsDirectory(tests.toAbsolutePath().toString())
                     .emitValidationReport(emitValidationReport)
                     .modelValidators(modelValidators)
                     .build()
                     .execute();
    }

    private void generateCodeFromIntermediateModel(IntermediateModel intermediateModel, Path outputDir) {
        Path sources = outputDir.resolve("generated-sources").resolve("sdk");
        Path resources = outputDir.resolve("generated-resources").resolve("sdk-resources");
        Path tests = outputDir.resolve("generated-test-sources").resolve("sdk-tests");

        CodeGenerator.builder()
                     .intermediateModel(intermediateModel)
                     .sourcesDirectory(sources.toAbsolutePath().toString())
                     .resourcesDirectory(resources.toAbsolutePath().toString())
                     .testsDirectory(tests.toAbsolutePath().toString())
                     .build()
                     .execute();
    }

    private static String readToString(Path p) throws IOException {
        ByteBuffer bb = ByteBuffer.wrap(Files.readAllBytes(p));
        return StandardCharsets.UTF_8.decode(bb).toString();
    }

    private static Path validationReportPath(Path root) {
        return root.resolve(Paths.get("generated-sources", "sdk", "models", VALIDATION_REPORT_NAME));
    }

    private EndpointTestSuiteModel getBrokenEndpointTestSuiteModel() throws IOException {
        String json = resourceAsString("incorrect-endpoint-tests.json");
        return Jackson.load(EndpointTestSuiteModel.class, json);
    }

    private ServiceModel getMissingRequestUriServiceModel() throws IOException {
        String json = resourceAsString("no-request-uri-operation-service.json");
        return Jackson.load(ServiceModel.class, json);
    }

    private ServiceModel getUriOnNonInputShapeServiceModel() throws IOException {
        String json = resourceAsString("uri-on-non-input-shape-service.json");
        return Jackson.load(ServiceModel.class, json);
    }

    private String resourceAsString(String name) throws IOException {
        ByteArrayOutputStream baos;
        try (InputStream resourceAsStream = getClass().getResourceAsStream(name)) {
            baos = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int read;
            while ((read = resourceAsStream.read(buffer)) != -1) {
                baos.write(buffer, 0, read);
            }
        }
        return StandardCharsets.UTF_8.decode(ByteBuffer.wrap(baos.toByteArray())).toString();
    }

    private static void deleteDirectory(Path dir) throws IOException {
        Files.walkFileTree(dir, new FileVisitor<Path>() {

            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {
                return FileVisitResult.TERMINATE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
