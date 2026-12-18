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

package software.amazon.awssdk.s3.mockserver.testarchive;

import java.util.stream.Stream;
import org.junit.jupiter.params.provider.Arguments;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.HttpClientFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.MultipartFeature;
import software.amazon.awssdk.s3.mockserver.client.feature.transport.RetryFeature;

public final class Sweeps {

    private Sweeps() {
    }

    public static Stream<Arguments> allAsyncWithMultipart() {
        return Sweep.clients()
                .group(HttpClientFeature.class, HttpClientFeature.AllAsync.class)
                .feature(MultipartFeature.class)
                .arguments();
    }

    public static Stream<Arguments> allWithMultipart() {
        return Sweep.clients()
                .group(HttpClientFeature.class, HttpClientFeature.All.class)
                .feature(MultipartFeature.class)
                .arguments();
    }

    public static Stream<Arguments> allAsyncWithMultipartWithoutRetries() {
        return Sweep.clients()
                .group(HttpClientFeature.class, HttpClientFeature.AllAsync.class)
                .feature(MultipartFeature.class)
                .feature(RetryFeature.class, RetryFeature.None.class)
                .arguments();
    }

    public static Stream<Arguments> nettyNio() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.NettyNio.class)
                .arguments();
    }

    public static Stream<Arguments> apacheAndNettyNio() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.Apache.class, HttpClientFeature.NettyNio.class)
                .arguments();
    }

    public static Stream<Arguments> allSync() {
        return Sweep.clients()
                .group(HttpClientFeature.class, HttpClientFeature.AllSync.class)
                .arguments();
    }

    public static Stream<Arguments> allSyncButAwsCrt() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.Apache.class, HttpClientFeature.Apache5.class,
                        HttpClientFeature.UrlConnection.class)
                .arguments();
    }

    public static Stream<Arguments> awsCrt() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.AwsCrt.class)
                .arguments();
    }

    public static Stream<Arguments> allAsync() {
        return Sweep.clients()
                .group(HttpClientFeature.class, HttpClientFeature.AllAsync.class)
                .arguments();
    }

    public static Stream<Arguments> allNonCrt() {
        return Sweep.clients()
                .group(HttpClientFeature.class, HttpClientFeature.AllNonCrt.class)
                .arguments();
    }

    public static Stream<Arguments> crtCreate() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.CrtCreate.class)
                .arguments();
    }

    public static Stream<Arguments> awsCrtAsync() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.AwsCrtAsync.class)
                .arguments();
    }

    public static Stream<Arguments> nettyNioAndAwsCrtAsync() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.NettyNio.class, HttpClientFeature.AwsCrtAsync.class)
                .arguments();
    }

    public static Stream<Arguments> nettyNioAndAwsCrtAsyncWithMultipartOn() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.NettyNio.class, HttpClientFeature.AwsCrtAsync.class)
                .feature(MultipartFeature.class, MultipartFeature.EnabledDefault.class)
                .arguments();
    }

    public static Stream<Arguments> nettyNioWithMultipartOn() {
        return Sweep.clients()
                .feature(HttpClientFeature.class, HttpClientFeature.NettyNio.class)
                .feature(MultipartFeature.class, MultipartFeature.EnabledDefault.class)
                .arguments();
    }
}
