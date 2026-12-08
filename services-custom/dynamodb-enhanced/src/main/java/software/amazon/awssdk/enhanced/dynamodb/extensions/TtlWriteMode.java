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

package software.amazon.awssdk.enhanced.dynamodb.extensions;

import software.amazon.awssdk.annotations.SdkPublicApi;
import software.amazon.awssdk.annotations.ThreadSafe;
import software.amazon.awssdk.enhanced.dynamodb.extensions.annotations.DynamoDbTimeToLiveAttribute;

/**
 * Controls how {@link TimeToLiveExtension} writes an auto-computed Time-To-Live (TTL) attribute value.
 * <p>
 * These modes only affect <b>per-item TTL attribute maintenance</b>. They do not enable or disable table-level TTL;
 * callers must invoke {@code updateTimeToLive(boolean)} on the mapped table explicitly.
 * <p>
 * A TTL attribute present in the write map takes precedence over auto-computation. On put, Java {@code null} TTL is
 * omitted ({@code ignoreNulls=true}), so auto-computation still runs. On update, omit the attribute (for example with
 * {@code ignoreNulls(true)}) to allow auto-computation; an explicit null typically removes the stored TTL.
 *
 * <p>Maintainer: replace {@code @since} with the AWS SDK for Java v2 version that first ships this API before release.
 *
 * @see DynamoDbTimeToLiveAttribute#writeMode()
 * @see TimeToLiveExtension
 * @since 2.45.0
 */
@SdkPublicApi
@ThreadSafe
public enum TtlWriteMode {
    /**
     * When no manual TTL value is present in the write and a usable base field is available, always compute and write
     * the TTL attribute (overwrite on put and update).
     * <p>
     * This is the default mode.
     */
    ALWAYS,

    /**
     * When no manual TTL value is present in the write and a usable base field is available, compute a candidate TTL
     * value and:
     * <ul>
     *   <li>on put-style writes, store it on the item;</li>
     *   <li>on update-style writes, set it only if the TTL attribute is absent in DynamoDB
     *   ({@code if_not_exists}).</li>
     * </ul>
     * Put replaces the item, so soft "set once" semantics apply to updates, not to full item replacement.
     */
    IF_NOT_EXISTS
}
