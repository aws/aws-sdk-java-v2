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
 * A <b>non-null</b> TTL value in the write map takes precedence over auto-computation (manual override), including a
 * loaded TTL kept on a {@code getItem} -> {@code updateItem} flow. On put, Java {@code null} TTL is omitted
 * ({@code ignoreNulls=true}), so auto-computation still runs when a usable base field is present. On update, a Java
 * {@code null} TTL becomes DynamoDB NULL under the default {@code ignoreNulls=false}: that NULL is not manual, so TTL
 * is recomputed when a usable base field is present, otherwise the NULL is stripped and the stored TTL is left
 * unchanged. Omitting TTL with {@code ignoreNulls(true)} also allows auto-computation when a usable base is present.
 *
 * @see DynamoDbTimeToLiveAttribute#writeMode()
 * @see TimeToLiveExtension
 */
@SdkPublicApi
@ThreadSafe
public enum TtlWriteMode {
    /**
     * When TTL is unset in the write (absent or DynamoDB NULL) and a usable base field is available, compute and write
     * the TTL attribute on put and update (overwrite).
     * <p>
     * This is the default mode. A non-null TTL already present in the write map is treated as manual and is not
     * refreshed.
     */
    RECOMPUTE_WHEN_UNSET,

    /**
     * When TTL is unset in the write (absent or DynamoDB NULL) and a usable base field is available, compute a
     * candidate TTL value and:
     * <ul>
     *   <li>on put-style writes, store it on the item (put replaces the whole item, so an existing stored TTL is
     *   overwritten);</li>
     *   <li>on update-style writes, set it only if the TTL attribute is absent in DynamoDB
     *   ({@code if_not_exists}).</li>
     * </ul>
     * Soft "set once" semantics therefore apply to updates, not to full item replacement via put.
     */
    UPDATE_IF_NOT_EXISTS
}
