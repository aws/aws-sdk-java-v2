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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import software.amazon.awssdk.codegen.model.config.customization.CustomizationConfig;
import software.amazon.awssdk.codegen.model.service.Member;
import software.amazon.awssdk.codegen.model.service.Operation;
import software.amazon.awssdk.codegen.model.service.ServiceModel;
import software.amazon.awssdk.codegen.model.service.Shape;
import software.amazon.awssdk.codegen.validation.ModelInvalidException;
import software.amazon.awssdk.codegen.validation.ValidationEntry;
import software.amazon.awssdk.codegen.validation.ValidationErrorId;
import software.amazon.awssdk.codegen.validation.ValidationErrorSeverity;

/**
 * Records which source claims each Java class name while the shape processors build the intermediate model, and fails when
 * two different sources claim the same name, which would otherwise cause one of them to be silently dropped.
 *
 * <p>When an operation's request or response shape collides with a model shape that no member uses, the request or response
 * shape is generated and the model shape is dropped without an error, because nothing refers to it. Only collisions between
 * two exception shapes can be allowed through {@link CustomizationConfig#getAllowedShapeNameCollisions()}, which names the
 * exception shape to generate for each Java class name. Any other collision would leave an operation or member pointing at
 * a missing or wrong class.
 */
final class ShapeNameCollisionChecker {

    private final CustomizationConfig customizationConfig;
    private final ServiceModel serviceModel;
    private final Map<String, Source> claimedNames = new HashMap<>();
    private final Set<String> usedAllowedCollisions = new HashSet<>();
    private final Set<String> replaceableNames = new HashSet<>();
    private Set<String> memberTargets;

    ShapeNameCollisionChecker(CustomizationConfig customizationConfig, ServiceModel serviceModel) {
        this.customizationConfig = customizationConfig;
        this.serviceModel = serviceModel;
    }

    /**
     * Claims {@code javaClassName} for {@code source}.
     *
     * @return true if the shape from {@code source} should be added to the intermediate model, replacing the earlier
     * exception in the caller's own map when the collision is allowed and {@code source} is the exception to keep, or false
     * if the shape from {@code source} should not be added: it is an allowed collision's exception that is not kept, or the
     * same model shape already claimed the name as an operation's request or response.
     * @throws ModelInvalidException if another source already claimed the name and the collision is not allowed.
     */
    boolean claim(String javaClassName, Source source) {
        Source existing = claimedNames.get(javaClassName);
        if (existing == null) {
            claimedNames.put(javaClassName, source);
            return true;
        }

        if (source.kind == Kind.MODEL && existing.isModeledOperationShape() && Objects.equals(existing.c2jName, source.c2jName)) {
            return false;
        }

        Source modelShape = operationShapeCollidingModelShape(existing, source);
        if (modelShape != null && !memberTargets().contains(modelShape.c2jName)) {
            if (modelShape == existing) {
                claimedNames.put(javaClassName, source);
                replaceableNames.add(javaClassName);
                return true;
            }
            return false;
        }

        boolean allowable = existing.kind == Kind.EXCEPTION && source.kind == Kind.EXCEPTION;
        String keptShapeName = allowedCollisions().get(javaClassName);
        if (allowable && keptShapeName != null) {
            usedAllowedCollisions.add(javaClassName);
            if (keptShapeName.equals(source.c2jName)) {
                claimedNames.put(javaClassName, source);
                return true;
            }
            return false;
        }

        throw ModelInvalidException.fromEntry(ValidationEntry.create(
            ValidationErrorId.SHAPE_NAME_COLLISION,
            ValidationErrorSeverity.DANGER,
            collisionMessage(javaClassName, existing, source, allowable, modelShape)));
    }

    /**
     * Returns true if a shape processor may replace the shape already added under {@code javaClassName}, because
     * {@link #claim} let a request or response shape take the name from a model shape that no member uses.
     */
    boolean isReplaceable(String javaClassName) {
        return replaceableNames.contains(javaClassName);
    }

    /**
     * Returns the model shape when one of {@code existing} and {@code incoming} is a model shape and the other is an
     * operation's request or response shape, or null otherwise.
     */
    private static Source operationShapeCollidingModelShape(Source existing, Source incoming) {
        if (existing.kind == Kind.MODEL && incoming.isOperationShape()) {
            return existing;
        }
        if (incoming.kind == Kind.MODEL && existing.isOperationShape()) {
            return incoming;
        }
        return null;
    }

    /**
     * Returns the names of the model shapes that a member of a shape reachable from an operation targets. Shapes that no
     * operation reaches are removed from the intermediate model, so their members do not count.
     */
    private Set<String> memberTargets() {
        if (memberTargets == null) {
            memberTargets = new HashSet<>();
            Set<String> reachable = new HashSet<>();
            Deque<String> pending = new ArrayDeque<>();
            for (Operation operation : serviceModel.getOperations().values()) {
                if (operation.getInput() != null) {
                    pending.add(operation.getInput().getShape());
                }
                if (operation.getOutput() != null) {
                    pending.add(operation.getOutput().getShape());
                }
                if (operation.getErrors() != null) {
                    operation.getErrors().forEach(error -> pending.add(error.getShape()));
                }
            }

            while (!pending.isEmpty()) {
                String shapeName = pending.remove();
                Shape shape = serviceModel.getShapes().get(shapeName);
                if (shape == null || !reachable.add(shapeName)) {
                    continue;
                }
                List<Member> members = new ArrayList<>();
                if (shape.getMembers() != null) {
                    members.addAll(shape.getMembers().values());
                }
                members.add(shape.getListMember());
                members.add(shape.getMapKeyType());
                members.add(shape.getMapValueType());
                for (Member member : members) {
                    if (member != null && member.getShape() != null) {
                        memberTargets.add(member.getShape());
                        pending.add(member.getShape());
                    }
                }
            }
        }
        return memberTargets;
    }

    /**
     * Fails if an entry in {@link CustomizationConfig#getAllowedShapeNameCollisions()} did not match an allowed collision,
     * or names a shape to keep that is not one of the colliding exception shapes.
     */
    void validateAllowedCollisions() {
        Set<String> unused = new TreeSet<>(allowedCollisions().keySet());
        unused.removeAll(usedAllowedCollisions);
        if (!unused.isEmpty()) {
            throw ModelInvalidException.fromEntry(ValidationEntry.create(
                ValidationErrorId.INVALID_CODEGEN_CUSTOMIZATION,
                ValidationErrorSeverity.DANGER,
                String.format("The allowedShapeNameCollisions customization lists %s, but no two exception shapes collide on "
                              + "those Java class names. Remove them from the customization.", unused)));
        }

        new TreeMap<>(allowedCollisions()).forEach((javaClassName, keptShapeName) -> {
            if (!keptShapeName.equals(claimedNames.get(javaClassName).c2jName)) {
                throw ModelInvalidException.fromEntry(ValidationEntry.create(
                    ValidationErrorId.INVALID_CODEGEN_CUSTOMIZATION,
                    ValidationErrorSeverity.DANGER,
                    String.format("The allowedShapeNameCollisions customization keeps shape '%s' for the Java class name '%s', "
                                  + "but that shape is not one of the exception shapes that collide on that name.",
                                  keptShapeName, javaClassName)));
            }
        });
    }

    private Map<String, String> allowedCollisions() {
        Map<String, String> allowed = customizationConfig.getAllowedShapeNameCollisions();
        return allowed == null ? Collections.emptyMap() : allowed;
    }

    private static String collisionMessage(String javaClassName, Source existing, Source incoming, boolean allowable,
                                           Source usedModelShape) {
        List<String> fixes = new ArrayList<>();
        if (existing.isNamedByModelShape() || incoming.isNamedByModelShape()) {
            fixes.add("rename a model shape with the renameShapes customization");
        }
        if (allowable) {
            fixes.add(String.format("map '%s' to the name of the exception shape to generate (for example '%s') in the "
                                    + "allowedShapeNameCollisions customization", javaClassName, incoming.c2jName));
        }

        StringBuilder message = new StringBuilder(String.format(
            "The %s and the %s both map to the Java class name '%s', so one of them would not be generated.",
            existing.description, incoming.description, javaClassName));
        if (!fixes.isEmpty()) {
            message.append(" To fix this, ").append(String.join(", or ", fixes)).append('.');
        }
        if (!existing.isNamedByModelShape() && !incoming.isNamedByModelShape()) {
            message.append(" The operation names map to the same Java class name, so the service model must give them "
                           + "distinct names.");
        }
        if (usedModelShape != null) {
            message.append(String.format(" The shape '%s' is used by a member of another shape, so it cannot be dropped.",
                                         usedModelShape.c2jName));
        }
        if (!allowable) {
            message.append(" Only collisions between two exception shapes can be allowed.");
        }
        if (existing.kind == Kind.EXCEPTION || incoming.kind == Kind.EXCEPTION) {
            message.append(" Renaming an exception shape can change the error code it matches for protocols that ignore "
                           + "the error trait's code.");
        }
        return message.toString();
    }

    private enum Kind {
        MODEL,
        EXCEPTION,
        REQUEST,
        RESPONSE,
        EMPTY_REQUEST,
        EMPTY_RESPONSE
    }

    /**
     * Where a shape in the intermediate model comes from.
     */
    static final class Source {
        private final Kind kind;
        private final String c2jName;
        private final String description;

        private Source(Kind kind, String c2jName, String description) {
            this.kind = kind;
            this.c2jName = c2jName;
            this.description = description;
        }

        static Source model(String c2jName) {
            return new Source(Kind.MODEL, c2jName, "shape '" + c2jName + "'");
        }

        static Source exception(String c2jName) {
            return new Source(Kind.EXCEPTION, c2jName, "exception shape '" + c2jName + "'");
        }

        static Source request(String operationName, String c2jName) {
            return new Source(Kind.REQUEST, c2jName,
                              "request shape '" + c2jName + "' of operation '" + operationName + "'");
        }

        static Source response(String operationName, String c2jName) {
            return new Source(Kind.RESPONSE, c2jName,
                              "response shape '" + c2jName + "' of operation '" + operationName + "'");
        }

        static Source emptyRequest(String operationName) {
            return new Source(Kind.EMPTY_REQUEST, null,
                              "empty request shape generated for operation '" + operationName + "'");
        }

        static Source emptyResponse(String operationName) {
            return new Source(Kind.EMPTY_RESPONSE, null,
                              "empty response shape generated for operation '" + operationName + "'");
        }

        private boolean isNamedByModelShape() {
            return kind == Kind.MODEL || kind == Kind.EXCEPTION;
        }

        private boolean isModeledOperationShape() {
            return kind == Kind.REQUEST || kind == Kind.RESPONSE;
        }

        private boolean isOperationShape() {
            return isModeledOperationShape() || kind == Kind.EMPTY_REQUEST || kind == Kind.EMPTY_RESPONSE;
        }
    }
}
