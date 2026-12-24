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

package software.amazon.awssdk.enhanced.dynamodb.model;

import java.util.function.Function;
import java.util.function.Supplier;
import software.amazon.awssdk.enhanced.dynamodb.Expression;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.internal.OptimisticLockingHelper;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Test-only abstraction over {@link DeleteItemEnhancedRequest} and {@link TransactDeleteItemEnhancedRequest}, which expose the
 * same optimistic locking behavior but share no common type. It lets one parameterized test exercise both request kinds.
 */
enum DeleteRequestKind {
    DELETE(() -> new DeleteBuilderView(DeleteItemEnhancedRequest.builder())),
    TRANSACT(() -> new TransactBuilderView(TransactDeleteItemEnhancedRequest.builder()));

    private final Supplier<RequestBuilder> builderSupplier;

    DeleteRequestKind(Supplier<RequestBuilder> builderSupplier) {
        this.builderSupplier = builderSupplier;
    }

    RequestBuilder builder() {
        return builderSupplier.get();
    }

    interface RequestBuilder {
        RequestBuilder key(Key key);

        RequestBuilder conditionExpression(Expression conditionExpression);

        RequestBuilder optimisticLocking(AttributeValue versionValue, String versionAttributeName);

        RequestView build();

        /**
         * Applies optimistic locking through {@code OptimisticLockingHelper#optimisticLocking}.
         */
        RequestView applyOptimisticLocking(AttributeValue versionValue, String versionAttributeName);

        /**
         * Applies optimistic locking through {@code OptimisticLockingHelper#conditionallyApplyOptimisticLocking}.
         */
        <T> RequestView conditionallyApplyOptimisticLocking(T keyItem, TableSchema<T> tableSchema);
    }

    /**
     * Exposes the members shared by both request types. {@code equals}, {@code hashCode} and {@code toString} delegate to the
     * wrapped request, and two views are only equal when they wrap requests of the same kind.
     */
    static final class RequestView {
        private final Object request;
        private final Supplier<Key> key;
        private final Supplier<Expression> conditionExpression;
        private final Supplier<RequestBuilder> toBuilder;

        private <R> RequestView(R request,
                                Function<R, Key> key,
                                Function<R, Expression> conditionExpression,
                                Function<R, RequestBuilder> toBuilder) {
            this.request = request;
            this.key = () -> key.apply(request);
            this.conditionExpression = () -> conditionExpression.apply(request);
            this.toBuilder = () -> toBuilder.apply(request);
        }

        Key key() {
            return key.get();
        }

        /**
         * Delegates on every call, so callers can observe whether the request returns a cached instance.
         */
        Expression conditionExpression() {
            return conditionExpression.get();
        }

        RequestBuilder toBuilder() {
            return toBuilder.get();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof RequestView)) {
                return false;
            }
            return request.equals(((RequestView) o).request);
        }

        @Override
        public int hashCode() {
            return request.hashCode();
        }

        @Override
        public String toString() {
            return request.toString();
        }
    }

    private static final class DeleteBuilderView implements RequestBuilder {
        private final DeleteItemEnhancedRequest.Builder builder;

        private DeleteBuilderView(DeleteItemEnhancedRequest.Builder builder) {
            this.builder = builder;
        }

        private static RequestView wrap(DeleteItemEnhancedRequest request) {
            return new RequestView(request,
                                   DeleteItemEnhancedRequest::key,
                                   DeleteItemEnhancedRequest::conditionExpression,
                                   r -> new DeleteBuilderView(r.toBuilder()));
        }

        @Override
        public RequestBuilder key(Key key) {
            builder.key(key);
            return this;
        }

        @Override
        public RequestBuilder conditionExpression(Expression conditionExpression) {
            builder.conditionExpression(conditionExpression);
            return this;
        }

        @Override
        public RequestBuilder optimisticLocking(AttributeValue versionValue, String versionAttributeName) {
            builder.optimisticLocking(versionValue, versionAttributeName);
            return this;
        }

        @Override
        public RequestView build() {
            return wrap(builder.build());
        }

        @Override
        public RequestView applyOptimisticLocking(AttributeValue versionValue, String versionAttributeName) {
            return wrap(OptimisticLockingHelper.optimisticLocking(builder, versionValue, versionAttributeName));
        }

        @Override
        public <T> RequestView conditionallyApplyOptimisticLocking(T keyItem, TableSchema<T> tableSchema) {
            return wrap(OptimisticLockingHelper.conditionallyApplyOptimisticLocking(builder, keyItem, tableSchema));
        }
    }

    private static final class TransactBuilderView implements RequestBuilder {
        private final TransactDeleteItemEnhancedRequest.Builder builder;

        private TransactBuilderView(TransactDeleteItemEnhancedRequest.Builder builder) {
            this.builder = builder;
        }

        private static RequestView wrap(TransactDeleteItemEnhancedRequest request) {
            return new RequestView(request,
                                   TransactDeleteItemEnhancedRequest::key,
                                   TransactDeleteItemEnhancedRequest::conditionExpression,
                                   r -> new TransactBuilderView(r.toBuilder()));
        }

        @Override
        public RequestBuilder key(Key key) {
            builder.key(key);
            return this;
        }

        @Override
        public RequestBuilder conditionExpression(Expression conditionExpression) {
            builder.conditionExpression(conditionExpression);
            return this;
        }

        @Override
        public RequestBuilder optimisticLocking(AttributeValue versionValue, String versionAttributeName) {
            builder.optimisticLocking(versionValue, versionAttributeName);
            return this;
        }

        @Override
        public RequestView build() {
            return wrap(builder.build());
        }

        @Override
        public RequestView applyOptimisticLocking(AttributeValue versionValue, String versionAttributeName) {
            return wrap(OptimisticLockingHelper.optimisticLocking(builder, versionValue, versionAttributeName));
        }

        @Override
        public <T> RequestView conditionallyApplyOptimisticLocking(T keyItem, TableSchema<T> tableSchema) {
            return wrap(OptimisticLockingHelper.conditionallyApplyOptimisticLocking(builder, keyItem, tableSchema));
        }
    }
}
