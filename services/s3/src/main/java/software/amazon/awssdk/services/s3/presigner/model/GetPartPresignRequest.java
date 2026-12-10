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

package software.amazon.awssdk.services.s3.presigner.model;

import java.time.Duration;
import java.util.function.Consumer;
import software.amazon.awssdk.annotations.Immutable;
import software.amazon.awssdk.annotations.NotThreadSafe;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.awscore.presigner.PresignRequest;
import software.amazon.awssdk.services.s3.model.GetPartRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.utils.Validate;
import software.amazon.awssdk.utils.builder.CopyableBuilder;
import software.amazon.awssdk.utils.builder.ToCopyableBuilder;

/**
 * A request to pre-sign a {@link GetPartRequest} so that it can be executed at a later time without requiring additional
 * signing or authentication.
 *
 * @see S3Presigner#presignGetPart(GetPartPresignRequest)
 * @see #builder()
 */
@SdkPublicApi
@Immutable
@ThreadSafe
public final class GetPartPresignRequest
        extends PresignRequest
        implements ToCopyableBuilder<GetPartPresignRequest.Builder, GetPartPresignRequest> {
    private final GetPartRequest getPartRequest;

    private GetPartPresignRequest(DefaultBuilder builder) {
        super(builder);
        this.getPartRequest = Validate.notNull(builder.getPartRequest, "getPartRequest");
    }

    /**
     * Create a builder that can be used to create a {@link GetPartPresignRequest}.
     *
     * @see S3Presigner#presignGetPart(GetPartPresignRequest)
     */
    public static Builder builder() {
        return new DefaultBuilder();
    }

    /**
     * Retrieve the {@link GetPartRequest} that should be presigned.
     */
    public GetPartRequest getPartRequest() {
        return getPartRequest;
    }

    @Override
    public Builder toBuilder() {
        return new DefaultBuilder(this);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        if (!super.equals(o)) {
            return false;
        }

        GetPartPresignRequest that = (GetPartPresignRequest) o;

        return getPartRequest.equals(that.getPartRequest);
    }

    @Override
    public int hashCode() {
        int result = super.hashCode();
        result = 31 * result + getPartRequest.hashCode();
        return result;
    }

    /**
     * A builder for a {@link GetPartPresignRequest}, created with {@link #builder()}.
     */
    @SdkPublicApi
    @NotThreadSafe
    public interface Builder extends PresignRequest.Builder,
                                     CopyableBuilder<GetPartPresignRequest.Builder, GetPartPresignRequest> {
        /**
         * Configure the {@link GetPartRequest} that should be presigned.
         */
        Builder getPartRequest(GetPartRequest getPartRequest);

        /**
         * Configure the {@link GetPartRequest} that should be presigned.
         * <p/>
         * This is a convenience method for invoking {@link #getPartRequest(GetPartRequest)} without needing to invoke
         * {@code GetPartRequest.builder()} or {@code build()}.
         */
        default Builder getPartRequest(Consumer<GetPartRequest.Builder> getPartRequest) {
            GetPartRequest.Builder builder = GetPartRequest.builder();
            getPartRequest.accept(builder);
            return getPartRequest(builder.build());
        }

        @Override
        Builder signatureDuration(Duration signatureDuration);

        @Override
        GetPartPresignRequest build();
    }

    @SdkInternalApi
    private static final class DefaultBuilder extends PresignRequest.DefaultBuilder<DefaultBuilder> implements Builder {
        private GetPartRequest getPartRequest;

        private DefaultBuilder() {
        }

        private DefaultBuilder(GetPartPresignRequest request) {
            super(request);
            this.getPartRequest = request.getPartRequest;
        }

        @Override
        public Builder getPartRequest(GetPartRequest getPartRequest) {
            this.getPartRequest = getPartRequest;
            return this;
        }

        @Override
        public GetPartPresignRequest build() {
            return new GetPartPresignRequest(this);
        }
    }
}
