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

package software.amazon.awssdk.authcrt.signer.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;
import software.amazon.awssdk.core.internal.InternalCoreExecutionAttribute;

class SigningUtilsTest {

    @Test
    void getSigningClock_whenExplicitClockIsPresent_usesExplicitClock() {
        Clock explicitClock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
        ExecutionAttributes attributes = ExecutionAttributes.builder()
                                                             .put(SigningUtils.SIGNING_CLOCK, explicitClock)
                                                             .put(InternalCoreExecutionAttribute.ATTEMPT_TIME_OFFSET,
                                                                  Duration.ofHours(1))
                                                             .put(SdkExecutionAttribute.TIME_OFFSET, 7_200)
                                                             .build();

        assertThat(SigningUtils.getSigningClock(attributes)).isSameAs(explicitClock);
    }

    @Test
    void getSigningClock_whenAttemptOffsetIsPresent_usesExactAttemptOffset() {
        Duration attemptTimeOffset = Duration.ofMinutes(7).plusMillis(750);
        ExecutionAttributes attributes = ExecutionAttributes.builder()
                                                             .put(InternalCoreExecutionAttribute.ATTEMPT_TIME_OFFSET,
                                                                  attemptTimeOffset)
                                                             .put(SdkExecutionAttribute.TIME_OFFSET, -3_600)
                                                             .build();

        long before = System.currentTimeMillis();
        long unadjustedTime = SigningUtils.getSigningClock(attributes).millis() + attemptTimeOffset.toMillis();
        long after = System.currentTimeMillis();

        assertThat(unadjustedTime).isBetween(before, after);
    }

    @Test
    void getSigningClock_whenOnlyLegacyOffsetIsPresent_usesLegacyOffset() {
        ExecutionAttributes attributes = ExecutionAttributes.builder()
                                                             .put(SdkExecutionAttribute.TIME_OFFSET, 42)
                                                             .build();

        long before = System.currentTimeMillis();
        long unadjustedTime = SigningUtils.getSigningClock(attributes).millis() + Duration.ofSeconds(42).toMillis();
        long after = System.currentTimeMillis();

        assertThat(unadjustedTime).isBetween(before, after);
    }
}
