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

import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClientExtension;
import software.amazon.awssdk.enhanced.dynamodb.update.UpdateExpression;

/**
 * Controls how update actions from the POJO item, {@link DynamoDbEnhancedClientExtension extensions}, and the request's
 * {@link UpdateExpression} are merged into a single update expression for DynamoDB.
 *
 * <p><b>{@link #LEGACY}</b> (default) &mdash; Concatenate all actions. DynamoDB fails the request if any document paths overlap.
 * Additionally, when a POJO field is {@code null}, its {@code REMOVE} is omitted if that attribute name also appears in an
 * extension or request expression, so the same name is not both removed and set in one call.
 *
 * <p><b>{@link #PRIORITIZE_HIGHER_SOURCE}</b> &mdash; Omits lower-priority actions whose <em>resolved document path</em>
 * overlaps a higher-priority path, using DynamoDB-style path segments. The action path is tokenized first ({@code #}
 * placeholders, {@code .} map access, and {@code [n]} list indexes). Each expression-name placeholder maps to
 * <em>one</em> path segment even when the attribute name contains {@code '.'}, {@code '['}, or {@code ']'}. Two paths
 * overlap if their segment lists are equal or one is a proper prefix of the other (parent/child). Sibling map keys and
 * different list indexes do not overlap.
 *
 * <p><b>When paths overlap:</b> the request wins over the extension over the POJO.
 *
 * <p><b>Extension-managed attributes:</b> With {@link #PRIORITIZE_HIGHER_SOURCE}, a request action that overlaps a path
 * written by an extension (for example {@link software.amazon.awssdk.enhanced.dynamodb.extensions.VersionedRecordExtension}
 * version increments or atomic-counter updates) replaces that extension action without an error. The extension's
 * condition expression, if any, is still applied separately. Prefer not to set the same attributes in the request
 * expression when you rely on those extensions; under {@link #LEGACY}, the same overlap is typically rejected by
 * DynamoDB ({@code Two document paths overlap}).
 *
 * <p><b>Placeholders and overlaps within one source:</b> Path resolution for {@link #PRIORITIZE_HIGHER_SOURCE} uses only
 * the expression attribute names map on <em>each individual action</em>. Placeholders are not inherited across actions in
 * the same {@link UpdateExpression}, and overlapping paths <em>within</em> one source (request, extension, or POJO) are
 * not removed by this strategy. An action whose {@code #token} is missing from its own names map is left unresolved for
 * overlap checks (for example {@code #m} does not match attribute {@code m}), which can leave conflicting actions in the
 * merged expression for DynamoDB to reject. Put the name mapping on every action that uses the placeholder.
 *
 * <p><b>How the merged expression is built:</b>
 * <ol>
 *   <li>Include all update actions from the request.</li>
 *   <li>Include an extension action only if its path does not overlap any request path.</li>
 *   <li>Include a POJO-derived action only if its path does not overlap any request path and does not overlap any extension
 *       action included in step 2.</li>
 * </ol>
 * <p>Extension actions omitted in step 2 are not part of the merged expression and are not considered when applying step 3.
 *
 * <p><b>Examples:</b>
 * <ul>
 *   <li>{@code profile.name} and {@code profile.city} &mdash; no overlap; both may appear in the merged expression.</li>
 *   <li>{@code profile} and {@code profile.name} &mdash; overlap; the lower-priority action is omitted.</li>
 *   <li>{@code items[0]} and {@code items[1]} &mdash; no overlap; both may appear in the merged expression.</li>
 *   <li>Two actions on {@code items[0]} &mdash; overlap; only the higher-priority source contributes its action.</li>
 *   <li>Top-level attributes {@code a} and {@code a.b} (via placeholders mapping to those names) &mdash; no overlap; a
 *       literal name that contains a dot is one segment, not a child of {@code a}.</li>
 * </ul>
 *
 * <p>Default: {@link #LEGACY}.
 *
 * @see UpdateItemEnhancedRequest.Builder#updateExpressionMergeStrategy(UpdateExpressionMergeStrategy)
 * @see TransactUpdateItemEnhancedRequest.Builder#updateExpressionMergeStrategy(UpdateExpressionMergeStrategy)
 */
@SdkPublicApi
public enum UpdateExpressionMergeStrategy {
    LEGACY,
    PRIORITIZE_HIGHER_SOURCE
}
