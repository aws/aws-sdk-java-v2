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

package software.amazon.awssdk.s3.mockserver.testarchive.helpers;

import java.security.SecureRandom;
import java.util.Optional;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.LifecycleMethodExecutionExceptionHandler;
import org.junit.jupiter.api.extension.TestExecutionExceptionHandler;
import software.amazon.awssdk.utils.SystemSetting;

public final class StressSeed implements TestExecutionExceptionHandler, LifecycleMethodExecutionExceptionHandler {

    public static final String SEED_PROPERTY = "mockserver.stress.seed";

    private static final SecureRandom SEEDS = new SecureRandom();

    private static final SystemSetting SEED_SETTING = new SystemSetting() {
        @Override
        public String property() {
            return SEED_PROPERTY;
        }

        @Override
        public String environmentVariable() {
            return "MOCKSERVER_STRESS_SEED";
        }

        @Override
        public String defaultValue() {
            return null;
        }
    };

    public static long randomUnlessPinned() {
        String pinned = SEED_SETTING.getStringValue().orElse(null);
        if (pinned == null || pinned.trim().isEmpty()) {
            return SEEDS.nextLong();
        }
        try {
            return Long.parseLong(pinned.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(SEED_PROPERTY + " is not a decimal seed: " + pinned, e);
        }
    }

    public interface Seeded {
        Optional<String> replay();
    }

    public static String replay(long seed, boolean pinnable) {
        return "perturbation seed " + seed + (pinnable ? "; replay with -PstressSeed=" + seed + " (system property "
                + SEED_PROPERTY + "=" + seed + " on the test JVM)"
                : " (fixed in source; re-run the row)");
    }

    @Override
    public void handleTestExecutionException(ExtensionContext context, Throwable throwable) throws Throwable {
        throw annotated(context, throwable);
    }

    @Override
    public void handleAfterEachMethodExecutionException(ExtensionContext context, Throwable throwable)
            throws Throwable {
        throw annotated(context, throwable);
    }

    private static Throwable annotated(ExtensionContext context, Throwable throwable) {
        context.getTestInstance()
                .filter(Seeded.class::isInstance)
                .flatMap(instance -> ((Seeded) instance).replay())
                .ifPresent(line -> throwable.addSuppressed(new ReplaySeed(line)));
        return throwable;
    }

    public static final class ReplaySeed extends RuntimeException {
        private static final long serialVersionUID = 1L;

        ReplaySeed(String line) {
            super(line, null, false, false);
        }
    }
}
