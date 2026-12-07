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

package software.amazon.awssdk.s3.mockserver.client;

import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.SdkHttpConfigurationOption;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;
import software.amazon.awssdk.utils.AttributeMap;

final class TrustAllBuilder {

    private static final AttributeMap TRUST_ALL = AttributeMap.builder()
            .put(SdkHttpConfigurationOption.TRUST_ALL_CERTIFICATES, true)
            .build();

    private TrustAllBuilder() {
    }

    static SdkHttpClient.Builder<?> sync(SdkHttpClient.Builder<?> delegate) {
        return new Sync(delegate);
    }

    static SdkAsyncHttpClient.Builder<?> async(SdkAsyncHttpClient.Builder<?> delegate) {
        return new Async(delegate);
    }

    static AttributeMap overDefaults(AttributeMap defaults) {
        return TRUST_ALL.merge(defaults);
    }

    private static final class Sync implements SdkHttpClient.Builder<Sync> {
        private final SdkHttpClient.Builder<?> delegate;

        Sync(SdkHttpClient.Builder<?> delegate) {
            this.delegate = delegate;
        }

        @Override
        public SdkHttpClient buildWithDefaults(AttributeMap serviceDefaults) {
            return delegate.buildWithDefaults(overDefaults(serviceDefaults));
        }
    }

    private static final class Async implements SdkAsyncHttpClient.Builder<Async> {
        private final SdkAsyncHttpClient.Builder<?> delegate;

        Async(SdkAsyncHttpClient.Builder<?> delegate) {
            this.delegate = delegate;
        }

        @Override
        public SdkAsyncHttpClient buildWithDefaults(AttributeMap serviceDefaults) {
            return delegate.buildWithDefaults(overDefaults(serviceDefaults));
        }
    }
}
