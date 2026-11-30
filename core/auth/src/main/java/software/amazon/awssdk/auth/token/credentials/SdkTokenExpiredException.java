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

package software.amazon.awssdk.auth.token.credentials;

import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.core.exception.SdkClientException;

/**
 * Thrown by an {@link SdkTokenProvider} when its cached token has expired and could not be refreshed, either because the token
 * lacks the information needed to refresh it or because the refresh attempt failed.
 *
 * <p>Unlike a token that is missing or malformed, an expired token does not affect credentials already obtained with it. For
 * example, the SSO credentials provider keeps using cached role credentials while they are valid when this is thrown.
 */
@SdkPublicApi
public final class SdkTokenExpiredException extends SdkClientException {
    private SdkTokenExpiredException(Builder b) {
        super(b);
    }

    /**
     * Returns an {@link SdkTokenExpiredException} with the given message.
     */
    public static SdkTokenExpiredException create(String message) {
        return builder().message(message).build();
    }

    /**
     * Returns an {@link SdkTokenExpiredException} with the given message and cause.
     */
    public static SdkTokenExpiredException create(String message, Throwable cause) {
        return builder().message(message).cause(cause).build();
    }

    @Override
    public Builder toBuilder() {
        return new BuilderImpl(this);
    }

    /**
     * Returns a builder for an {@link SdkTokenExpiredException}.
     */
    public static Builder builder() {
        return new BuilderImpl();
    }

    /**
     * A builder for an {@link SdkTokenExpiredException}.
     */
    public interface Builder extends SdkClientException.Builder {
        @Override
        Builder message(String message);

        @Override
        Builder cause(Throwable cause);

        @Override
        Builder writableStackTrace(Boolean writableStackTrace);

        @Override
        Builder numAttempts(Integer numAttempts);

        @Override
        SdkTokenExpiredException build();
    }

    private static final class BuilderImpl extends SdkClientException.BuilderImpl implements Builder {
        private BuilderImpl() {
        }

        private BuilderImpl(SdkTokenExpiredException ex) {
            super(ex);
        }

        @Override
        public Builder message(String message) {
            this.message = message;
            return this;
        }

        @Override
        public Builder cause(Throwable cause) {
            this.cause = cause;
            return this;
        }

        @Override
        public Builder writableStackTrace(Boolean writableStackTrace) {
            this.writableStackTrace = writableStackTrace;
            return this;
        }

        @Override
        public Builder numAttempts(Integer numAttempts) {
            this.numAttempts = numAttempts;
            return this;
        }

        @Override
        public SdkTokenExpiredException build() {
            return new SdkTokenExpiredException(this);
        }
    }
}
