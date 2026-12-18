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

package software.amazon.awssdk.http.crt.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ConnectException;
import java.util.concurrent.CompletionException;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import software.amazon.awssdk.crt.CRT;
import software.amazon.awssdk.crt.CrtRuntimeException;
import software.amazon.awssdk.crt.http.HttpException;
import software.amazon.awssdk.crt.http.HttpStreamManager;
import software.amazon.awssdk.http.HttpMetric;
import software.amazon.awssdk.metrics.MetricCollection;
import software.amazon.awssdk.metrics.MetricCollector;

public class CrtUtilsTest {
    private static final String MAX_PENDING_MESSAGE =
        "Maximum pending connection acquisitions exceeded. The request rate is too high for the client to keep up.";
    private static final String ACQUIRE_TIMEOUT_MESSAGE = "Acquire operation took longer than the configured maximum time.";

    /**
     * Locks in retryability of CRT error codes that are NOT classified as transient by the native
     * {@code CRT.awsIsTransientError} but should be wrapped in {@link IOException} so the SDK retry
     * layer treats them as recoverable. Codes correspond to entries in {@code enum aws_common_error}
     * in aws-c-common and {@code enum aws_http_errors} in aws-c-http.
     */
    @ParameterizedTest
    @ValueSource(ints = {
        45,   // AWS_ERROR_MAX_FDS_EXCEEDED
        2073, // AWS_ERROR_HTTP_CHANNEL_THROUGHPUT_FAILURE (health check failure)
        2076, // AWS_ERROR_HTTP_GOAWAY_RECEIVED
        2085, // AWS_ERROR_HTTP_MAX_CONCURRENT_STREAMS_EXCEEDED
        2087, // AWS_ERROR_HTTP_STREAM_MANAGER_CONNECTION_ACQUIRE_FAILURE
        2092, // AWS_ERROR_HTTP_RESPONSE_FIRST_BYTE_TIMEOUT
        2093  // AWS_ERROR_HTTP_CONNECTION_MANAGER_ACQUISITION_TIMEOUT
    })
    public void wrapWithIoExceptionIfRetryable_retryableCode_wrapsInIOException(int errorCode) {
        HttpException httpException = new HttpException(errorCode);

        Throwable result = CrtUtils.wrapWithIoExceptionIfRetryable(httpException);

        assertThat(result).isInstanceOf(IOException.class).hasCause(httpException);
    }

    /**
     * Locks in non-retryability for codes that were deliberately considered and rejected during the
     * allowlist analysis (PR #6812 retry-classifier regression follow-up). Each code below has a
     * specific reason it must NOT auto-retry; without this guard a future contributor could re-add one
     * without revisiting the rationale.
     */
    @ParameterizedTest
    @ValueSource(ints = {
        2074, // AWS_ERROR_HTTP_PROTOCOL_ERROR - on-wire parse failure; deterministic for a misbehaving peer
        2077, // AWS_ERROR_HTTP_RST_STREAM_RECEIVED - H2 stream reset; existing H2ErrorTest pins non-retry
        2078, // AWS_ERROR_HTTP_RST_STREAM_SENT - symmetric to 2077
        2079, // AWS_ERROR_HTTP_STREAM_NOT_ACTIVATED - API misuse on manual write
        2080, // AWS_ERROR_HTTP_STREAM_HAS_COMPLETED - API misuse or secondary signal during teardown
        2094, // AWS_ERROR_HTTP_CONNECTION_MANAGER_MAX_PENDING_ACQUISITIONS_EXCEEDED - client-side overload; matches Netty
        2095  // AWS_ERROR_HTTP_STREAM_CANCELLED - explicit cancel by SDK abort path; not server-induced
    })
    public void wrapWithIoExceptionIfRetryable_nonRetryableCode_returnsHttpExceptionUnchanged(int errorCode) {
        HttpException httpException = new HttpException(errorCode);

        Throwable result = CrtUtils.wrapWithIoExceptionIfRetryable(httpException);

        assertThat(result).isSameAs(httpException);
    }

    @Test
    public void maxFdsExceededErrorCode_matchesCrtErrorName() {
        assertThat(CRT.awsErrorName(CrtUtils.CRT_MAX_FDS_EXCEEDED)).isEqualTo("AWS_ERROR_MAX_FDS_EXCEEDED");
    }

    @Test
    public void wrapCrtException_maxFdsExceeded_wrapsInIOExceptionWithFileDescriptorHint() {
        HttpException httpException = new HttpException(CrtUtils.CRT_MAX_FDS_EXCEEDED);

        Throwable result = CrtUtils.wrapCrtException(httpException);

        assertThat(result).isExactlyInstanceOf(IOException.class)
                          .hasMessageStartingWith("Failed to open a socket, so the request was not sent: "
                                                  + httpException.getMessage())
                          .hasMessageContaining("The process has reached its file descriptor limit. Reuse SDK clients "
                                                + "instead of creating new ones")
                          .hasCause(httpException);
    }

    /**
     * TLS negotiation failures must chain the original {@link HttpException} (with its CRT error code)
     * as cause, so callers can differentiate transient from persistent failures.
     */
    @Test
    public void wrapCrtException_tlsNegotiationError_wrapsInSslHandshakeExceptionWithCause() {
        HttpException httpException = new HttpException(CrtUtils.CRT_TLS_NEGOTIATION_ERROR_CODE);

        Throwable result = CrtUtils.wrapCrtException(httpException);

        assertThat(result).isInstanceOf(SSLHandshakeException.class)
                          .hasMessage(httpException.getMessage())
                          .hasCause(httpException);
        assertThat(((HttpException) result.getCause()).getErrorCode())
            .isEqualTo(CrtUtils.CRT_TLS_NEGOTIATION_ERROR_CODE);
    }

    /**
     * Socket timeouts must chain the original {@link HttpException} as cause.
     */
    @Test
    public void wrapCrtException_socketTimeout_wrapsInConnectExceptionWithCause() {
        HttpException httpException = new HttpException(CrtUtils.CRT_SOCKET_TIMEOUT);

        Throwable result = CrtUtils.wrapCrtException(httpException);

        assertThat(result).isInstanceOf(ConnectException.class)
                          .hasMessage(httpException.getMessage())
                          .hasCause(httpException);
        assertThat(((HttpException) result.getCause()).getErrorCode())
            .isEqualTo(CrtUtils.CRT_SOCKET_TIMEOUT);
    }

    @Test
    public void reportMetrics_streamManagerClosed_reportsAcquireDurationAndMaxConcurrencyOnly() {
        HttpStreamManager streamManager = Mockito.mock(HttpStreamManager.class);
        Mockito.when(streamManager.getMaxConnections()).thenReturn(10);
        Mockito.when(streamManager.getManagerMetrics())
               .thenThrow(new IllegalStateException("HttpClientConnectionManager has been closed, can't fetch metrics"));
        MetricCollector metricCollector = MetricCollector.create("test");

        CrtUtils.reportMetrics(streamManager, metricCollector, System.nanoTime());

        MetricCollection metrics = metricCollector.collect();
        assertThat(metrics.metricValues(HttpMetric.CONCURRENCY_ACQUIRE_DURATION)).hasSize(1);
        assertThat(metrics.metricValues(HttpMetric.MAX_CONCURRENCY)).containsExactly(10);
        assertThat(metrics.metricValues(HttpMetric.AVAILABLE_CONCURRENCY)).isEmpty();
        assertThat(metrics.metricValues(HttpMetric.LEASED_CONCURRENCY)).isEmpty();
        assertThat(metrics.metricValues(HttpMetric.PENDING_CONCURRENCY_ACQUIRES)).isEmpty();
    }

    @Test
    public void wrapCrtException_connectionManagerMaxPendingAcquisitionsExceeded_wrapsWithMaxPendingMessage() {
        HttpException httpException = new HttpException(CrtUtils.CRT_CONNECTION_MANAGER_MAX_PENDING_ACQUISITIONS_EXCEEDED);

        Throwable result = CrtUtils.wrapCrtException(httpException);

        assertThat(result).isExactlyInstanceOf(IllegalStateException.class)
                          .hasMessageStartingWith(MAX_PENDING_MESSAGE)
                          .hasCause(httpException);
    }

    @Test
    public void wrapCrtException_streamManagerMaxPendingAcquisitionsExceeded_wrapsWithMaxPendingMessage() {
        CrtRuntimeException crtException =
            new CrtRuntimeException(CrtUtils.CRT_STREAM_MANAGER_MAX_PENDING_ACQUISITIONS_EXCEEDED);

        Throwable result = CrtUtils.wrapCrtException(new CompletionException(crtException));

        assertThat(result).isExactlyInstanceOf(IllegalStateException.class)
                          .hasMessageStartingWith(MAX_PENDING_MESSAGE)
                          .hasCause(crtException);
    }

    @Test
    public void isMaxPendingAcquisitionsExceeded_wrappedRejection_returnsTrue() {
        Throwable rejection = CrtUtils.wrapCrtException(
            new HttpException(CrtUtils.CRT_CONNECTION_MANAGER_MAX_PENDING_ACQUISITIONS_EXCEEDED));

        assertThat(CrtUtils.isMaxPendingAcquisitionsExceeded(rejection)).isTrue();
    }

    @Test
    public void isMaxPendingAcquisitionsExceeded_otherIllegalStateException_returnsFalse() {
        IllegalStateException other = new IllegalStateException("Client is closed", new HttpException(2087));

        assertThat(CrtUtils.isMaxPendingAcquisitionsExceeded(other)).isFalse();
    }

    @Test
    public void wrapCrtException_connectionManagerAcquisitionTimeout_wrapsInIOExceptionWithAcquireTimeoutMessage() {
        HttpException httpException = new HttpException(CrtUtils.CRT_CONNECTION_MANAGER_ACQUISITION_TIMEOUT);

        Throwable result = CrtUtils.wrapCrtException(new CompletionException(httpException));

        assertThat(result).isExactlyInstanceOf(IOException.class)
                          .hasMessageStartingWith(ACQUIRE_TIMEOUT_MESSAGE)
                          .hasCause(httpException);
    }

    @Test
    public void wrapCrtException_streamManagerAcquisitionTimeout_wrapsInIOExceptionWithAcquireTimeoutMessage() {
        CrtRuntimeException crtException = new CrtRuntimeException(CrtUtils.CRT_STREAM_MANAGER_ACQUISITION_TIMEOUT);

        Throwable result = CrtUtils.wrapCrtException(new CompletionException(crtException));

        assertThat(result).isExactlyInstanceOf(IOException.class)
                          .hasMessageStartingWith(ACQUIRE_TIMEOUT_MESSAGE)
                          .hasCause(crtException);
    }

    @Test
    public void wrapCrtException_otherCrtRuntimeException_wrapsInIOException() {
        CrtRuntimeException crtException = new CrtRuntimeException(2087);

        Throwable result = CrtUtils.wrapCrtException(crtException);

        assertThat(result).isInstanceOf(IOException.class).hasCause(crtException);
    }
}
