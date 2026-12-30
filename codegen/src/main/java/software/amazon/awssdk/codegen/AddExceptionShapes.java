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

import java.util.HashMap;
import java.util.Map;
import software.amazon.awssdk.codegen.internal.Utils;
import software.amazon.awssdk.codegen.model.intermediate.OperationModel;
import software.amazon.awssdk.codegen.model.intermediate.ShapeModel;
import software.amazon.awssdk.codegen.model.intermediate.ShapeType;
import software.amazon.awssdk.codegen.model.service.ErrorTrait;
import software.amazon.awssdk.codegen.model.service.Shape;

/**
 * Constructs the exception shapes for the intermediate model. Analyzes the operations in the
 * service model to identify the exception shapes that are to be generated.
 */
final class AddExceptionShapes extends AddShapes implements IntermediateModelShapeProcessor {

    AddExceptionShapes(IntermediateModelBuilder builder) {
        super(builder);
    }

    @Override
    public Map<String, ShapeModel> process(Map<String, OperationModel> currentOperations,
                                           Map<String, ShapeModel> currentShapes) {
        return constructExceptionShapes();
    }

    private Map<String, ShapeModel> constructExceptionShapes() {
        // Java shape models, to be constructed
        Map<String, ShapeModel> javaShapes = new HashMap<>();

        for (Map.Entry<String, Shape> kvp : getServiceModel().getShapes().entrySet()) {
            if (kvp.getValue().isException()) {
                Shape shape = kvp.getValue();
                String errorShapeName = kvp.getKey();
                String javaClassName = getNamingStrategy().getExceptionName(errorShapeName);

                ShapeModel exceptionShapeModel = generateShapeModel(javaClassName,
                                                                    errorShapeName);

                exceptionShapeModel.setType(ShapeType.Exception.getValue());
                exceptionShapeModel.setErrorCode(getErrorCode(errorShapeName));
                exceptionShapeModel.setQueryCompatibleErrorCode(getQueryCompatibleErrorCode(shape.getError()));
                exceptionShapeModel.setHttpStatusCode(getHttpStatusCode(errorShapeName));
                exceptionShapeModel.withIsRetryable(shape.isRetryable());
                exceptionShapeModel.withIsThrottling(shape.isThrottling());
                if (exceptionShapeModel.getDocumentation() == null) {
                    exceptionShapeModel.setDocumentation(shape.getDocumentation());
                }

                if (getShapeNameCollisionChecker().claim(javaClassName,
                                                         ShapeNameCollisionChecker.Source.exception(errorShapeName))) {
                    javaShapes.put(javaClassName, exceptionShapeModel);
                }
            }
        }

        return javaShapes;
    }

    /**
     * The error code may be overridden for query or rest protocols via the error trait on the
     * exception shape. If the error code isn't overridden and for all other protocols other than
     * query or rest the error code should just be the shape name
     */
    private String getErrorCode(String errorShapeName) {
        ErrorTrait errorTrait = getServiceModel().getShapes().get(errorShapeName).getError();
        if (isErrorCodeOverridden(errorTrait)) {
            return errorTrait.getCode();
        } else {
            return errorShapeName;
        }
    }

    /**
     * For an awsQueryCompatible service, the client reports the error code from the x-amzn-query-error response header
     * (see AwsJsonProtocolErrorUnmarshaller#getEffectiveErrorCode). The service sends the error trait code in that header,
     * so return it even for protocols that ignore it when registering the exception.
     */
    private String getQueryCompatibleErrorCode(ErrorTrait errorTrait) {
        boolean awsQueryCompatible = getServiceModel().getMetadata().getAwsQueryCompatible() != null;
        if (awsQueryCompatible && errorTrait != null && !Utils.isNullOrEmpty(errorTrait.getCode())) {
            return errorTrait.getCode();
        }
        return null;
    }

    private boolean isErrorCodeOverridden(ErrorTrait errorTrait) {
        return protocolSupportsErrorCodeOverride() && errorTrait != null && !Utils.isNullOrEmpty(errorTrait.getCode());
    }

    // JSON (ie non-rest) and smithy-rpc-v2-cbor should ignore the AwsQueryError trait
    // error code on the deserialized exceptions is parsed based on the awsQueryCompatible trait in:
    // AwsJsonProtocolErrorUnmarshaller#getEffectiveErrorCode
    private boolean protocolSupportsErrorCodeOverride() {
        return !getProtocol().equals("json") && !getProtocol().equals("smithy-rpc-v2-cbor");
    }

    private Integer getHttpStatusCode(String errorShapeName) {
        ErrorTrait errorTrait = getServiceModel().getShapes().get(errorShapeName).getError();
        return errorTrait != null ? errorTrait.getHttpStatusCode() : null;
    }
}
