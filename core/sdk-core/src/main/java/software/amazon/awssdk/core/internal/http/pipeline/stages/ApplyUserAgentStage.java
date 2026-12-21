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

package software.amazon.awssdk.core.internal.http.pipeline.stages;

import static software.amazon.awssdk.core.internal.useragent.UserAgentConstant.BUSINESS_METADATA;
import static software.amazon.awssdk.core.internal.useragent.UserAgentConstant.SLASH;
import static software.amazon.awssdk.core.internal.useragent.UserAgentConstant.SPACE;
import static software.amazon.awssdk.core.internal.useragent.UserAgentConstant.appendSpaceAndField;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import software.amazon.awssdk.annotations.SdkInternalApi;
import software.amazon.awssdk.core.ApiName;
import software.amazon.awssdk.core.RequestOverrideConfiguration;
import software.amazon.awssdk.core.SelectedAuthScheme;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkInternalExecutionAttribute;
import software.amazon.awssdk.core.internal.http.HttpClientDependencies;
import software.amazon.awssdk.core.internal.http.RequestExecutionContext;
import software.amazon.awssdk.core.internal.http.pipeline.MutableRequestToRequestPipeline;
import software.amazon.awssdk.core.internal.useragent.UserAgentHeaderCache;
import software.amazon.awssdk.core.useragent.AdditionalMetadata;
import software.amazon.awssdk.core.useragent.BusinessMetricCollection;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.identity.spi.Identity;
import software.amazon.awssdk.utils.CompletableFutureUtils;
import software.amazon.awssdk.utils.Pair;
import software.amazon.awssdk.utils.StringUtils;

/**
 * A stage for adding the user agent header to the request, after retrieving the current string
 * from execution attributes and adding any additional information.
 *
 * <p>Header values are reused across requests through the client's {@link UserAgentHeaderCache}.
 */
@SdkInternalApi
public class ApplyUserAgentStage implements MutableRequestToRequestPipeline {

    public static final String HEADER_USER_AGENT = "User-Agent";
    public static final String SDK_METRICS = "sdk-metrics";

    private static final Pair<List<ApiName>, Collection<String>> NO_API_NAMES =
        Pair.of(Collections.emptyList(), Collections.emptyList());

    // Room for the usual per-request additions: metadata, business metrics and a short suffix.
    private static final int PER_REQUEST_CAPACITY = 64;

    private final UserAgentHeaderCache.Snapshot userAgent;

    public ApplyUserAgentStage(HttpClientDependencies dependencies) {
        this.userAgent = dependencies.userAgentHeaderCache().forConfiguration(dependencies.clientConfiguration());
    }

    @Override
    public SdkHttpFullRequest.Builder execute(SdkHttpFullRequest.Builder request,
                                              RequestExecutionContext context) throws Exception {

        if (userAgent.userAgentInAdditionalHeaders()) {
            return request;
        }
        RequestOverrideConfiguration requestConfig = context.requestConfig();
        if (hasUserAgentInRequestConfig(requestConfig)) {
            return request;
        }
        String headerValue = finalizeUserAgent(context, requestConfig);
        return request.putHeader(HEADER_USER_AGENT, headerValue);
    }

    /**
     * Checks if User-Agent header is present in request override configs.
     * We skip adding user-agent in the ApplyUserAgentStage if user has set "User-Agent" header at request level
     */
    private static boolean hasUserAgentInRequestConfig(RequestOverrideConfiguration requestConfig) {
        Map<String, List<String>> requestHeaders = requestConfig.headers();
        if (requestHeaders == null) {
            return false;
        }
        return requestHeaders.containsKey(HEADER_USER_AGENT);
    }

    /**
     * The final value sent in the user agent header consists of
     * <ol>
     *     <li>an optional user provided prefix</li>
     *     <li>SDK user agent values (governed by a common specification)</li>
     *     <li>an optional set of API names, expressed as name/version pairs</li>
     *     <li>an optional user provided suffix</li>
     * </ol>
     * <p>
     * In general, usage of the optional values is discouraged since they do not follow a specification and can make
     * the user agent too long.
     * <p>
     * The SDK user agent values are constructed from static system values, client level values and request level
     * values. This method adds request level values directly after the retrieved SDK client user agent string.
     */
    private String finalizeUserAgent(RequestExecutionContext context, RequestOverrideConfiguration requestConfig) {
        ExecutionAttributes executionAttributes = context.executionAttributes();

        //separate apiNames into opaque customer added values and known values added internally as metrics
        Pair<List<ApiName>, Collection<String>> groupedApiNames = groupApiNames(requestConfig.apiNames());
        List<ApiName> customApiNames = groupedApiNames.left();

        List<AdditionalMetadata> userAgentMetadata =
            executionAttributes.getAttribute(SdkInternalExecutionAttribute.USER_AGENT_METADATA);
        BusinessMetricCollection businessMetrics = businessMetrics(executionAttributes, groupedApiNames.right());

        // The key is the metric list, not the bounded string built from it, so it assumes that every collection uses
        // the default byte bound, as the pipeline's collections do.
        List<String> recordedMetrics = businessMetrics.recordedMetrics();
        String headerValue = userAgent.headerValue(recordedMetrics, userAgentMetadata, customApiNames);
        if (headerValue == null) {
            headerValue = buildUserAgent(userAgentMetadata, businessMetrics, customApiNames);
            userAgent.retainHeaderValue(recordedMetrics, userAgentMetadata, customApiNames, headerValue);
        }
        return headerValue;
    }

    private String buildUserAgent(List<AdditionalMetadata> userAgentMetadata,
                                  BusinessMetricCollection businessMetrics,
                                  List<ApiName> customApiNames) {
        //create builder for the user agent string
        String prefix = userAgent.prefix();
        StringBuilder javaUserAgent = new StringBuilder(prefix.length() + PER_REQUEST_CAPACITY);
        javaUserAgent.append(prefix);

        //add useragent metadata from execution context
        if (userAgentMetadata != null) {
            for (AdditionalMetadata metadata : userAgentMetadata) {
                javaUserAgent.append(SPACE).append(metadata);
            }
        }

        if (!businessMetrics.recordedMetrics().isEmpty()) {
            appendSpaceAndField(javaUserAgent, BUSINESS_METADATA, businessMetrics.asBoundedString());
        }

        //Any ApiName value that isn't known is added to the end of the user agent
        appendRequestApiNames(javaUserAgent, customApiNames);

        String userSuffix = userAgent.suffix();
        if (userSuffix != null) {
            javaUserAgent.append(SPACE).append(userSuffix);
        }

        return javaUserAgent.toString();
    }

    private static Pair<List<ApiName>, Collection<String>> groupApiNames(List<ApiName> input) {
        if (input.isEmpty()) {
            return NO_API_NAMES;
        }
        if (!containsSdkMetrics(input)) {
            return Pair.of(input, Collections.emptyList());
        }
        List<ApiName> customApiNames = new ArrayList<>();
        Collection<String> metricsFromApiNames = new ArrayList<>();
        for (ApiName requestApiName : input) {
            if (requestApiName.name().equals(SDK_METRICS)) {
                metricsFromApiNames.add(requestApiName.version());
            } else {
                customApiNames.add(requestApiName);
            }
        }
        return Pair.of(customApiNames, metricsFromApiNames);
    }

    private static boolean containsSdkMetrics(List<ApiName> apiNames) {
        for (ApiName apiName : apiNames) {
            if (apiName.name().equals(SDK_METRICS)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Adds the {@code sdk-metrics} api names and then the name of the provider that resolved the identity to the call's
     * business metric collection, and returns that collection.
     */
    private static BusinessMetricCollection businessMetrics(ExecutionAttributes executionAttributes,
                                                            Collection<String> metricsFromApiNames) {
        BusinessMetricCollection businessMetrics =
            executionAttributes.getAttribute(SdkInternalExecutionAttribute.BUSINESS_METRICS);
        if (businessMetrics == null) {
            businessMetrics = new BusinessMetricCollection();
        }
        businessMetrics.merge(metricsFromApiNames);

        String providerName = identityProviderName(executionAttributes);
        if (!StringUtils.isBlank(providerName)) {
            businessMetrics.addMetric(providerName);
        }
        return businessMetrics;
    }

    private static String identityProviderName(ExecutionAttributes executionAttributes) {
        SelectedAuthScheme<?> selectedAuthScheme =
            executionAttributes.getAttribute(SdkInternalExecutionAttribute.SELECTED_AUTH_SCHEME);
        if (selectedAuthScheme == null) {
            return null;
        }
        Identity identity = CompletableFutureUtils.joinLikeSync(selectedAuthScheme.identity());
        if (identity == null) {
            return null;
        }
        return identity.providerName().orElse(null);
    }

    /**
     * This structure is used for external users as well as for internal tracking of features.
     * It's not governed by a specification.
     * Internal usage should be migrated to business metrics or another designated metadata field,
     * leaving these values to be completely user-set, in which case the result would in most cases be empty.
     * <p>
     * Currently tracking these SDK values (remove from list as they're migrated):
     * PAGINATED/sdk-version, hll/s3Multipart, hll/ddb-enh, hll/cw-mp, hll/waiter, hll/cross-region, ft/s3-transfer
     */
    private static void appendRequestApiNames(StringBuilder javaUserAgent, List<ApiName> requestApiNames) {
        for (ApiName apiName : requestApiNames) {
            javaUserAgent.append(SPACE)
                         .append(apiName.name())
                         .append(SLASH)
                         .append(apiName.version());
        }
    }
}