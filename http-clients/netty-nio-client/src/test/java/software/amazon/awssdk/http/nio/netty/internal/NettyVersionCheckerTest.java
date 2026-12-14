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

package software.amazon.awssdk.http.nio.netty.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.testutils.LogCaptor;

/**
 * Tests that {@link NettyVersionChecker} warns once when Netty 4.1 and 4.2 modules are mixed.
 */
public class NettyVersionCheckerTest {

    @Test
    public void check_whenAllModulesOnNetty42_logsNothing() {
        assertThat(warningsFrom(versions("4.2.22.Final", "4.2.22.Final", "4.2.22.Final"))).isEmpty();
    }

    @Test
    public void check_whenModulesMixNetty41And42_logsOneWarningNamingEachModule() {
        List<String> warnings = warningsFrom(versions("4.2.22.Final", "4.1.138.Final", "4.2.22.Final"));

        assertThat(warnings).hasSize(1);
        assertThat(warnings.get(0)).contains("netty-common 4.2.22.Final",
                                             "netty-handler 4.1.138.Final",
                                             "netty-codec-http 4.2.22.Final")
                                    .endsWith("import io.netty:netty-bom at the Netty version used by this "
                                              + "AWS SDK release.");
    }

    @Test
    public void check_whenModulesMixNetty42Patches_logsNothing() {
        assertThat(warningsFrom(versions("4.2.22.Final", "4.2.21.Final", "4.2.22.Final"))).isEmpty();
    }

    @Test
    public void check_whenVersionsMissing_logsNothing() {
        assertThat(warningsFrom(versions(null, "4.1.138.Final", null))).isEmpty();
    }

    @Test
    public void check_whenVersionIsNotNetty41Or42_ignoresIt() {
        assertThat(warningsFrom(versions("2.60.4", "4.2.22.Final", "4.2.22.Final"))).isEmpty();
    }

    @Test
    public void check_whenVersionContainsLineBreak_escapesWarning() {
        List<String> warnings = warningsFrom(versions("4.2.22.Final", "4.1.138.Final\nforged", "4.2.22.Final"));

        assertThat(warnings).hasSize(1);
        assertThat(warnings.get(0)).doesNotContain("\n").contains("4.1.138.Final\\nforged");
    }

    @Test
    public void check_whenCalledTwice_logsOnlyOnce() {
        NettyVersionChecker checker = new NettyVersionChecker(() -> versions("4.2.22.Final", "4.1.138.Final", "4.2.22.Final"));
        try (LogCaptor logCaptor = LogCaptor.create(Level.WARN)) {
            checker.check();
            checker.check();

            assertThat(warnings(logCaptor)).hasSize(1);
        }
    }

    @Test
    public void check_whenVersionLookupFails_doesNotThrow() {
        NettyVersionChecker checker = new NettyVersionChecker(() -> {
            throw new NoClassDefFoundError("io/netty/handler/ssl/SslHandler");
        });
        try (LogCaptor logCaptor = LogCaptor.create(Level.WARN)) {
            assertThatCode(checker::check).doesNotThrowAnyException();
            assertThat(warnings(logCaptor)).isEmpty();
        }
    }

    @Test
    public void warnOnceIfMixedVersions_whenClasspathHasOneNettyLine_logsNothing() {
        try (LogCaptor logCaptor = LogCaptor.create(Level.WARN)) {
            NettyVersionChecker.warnOnceIfMixedVersions();

            assertThat(warnings(logCaptor)).isEmpty();
        }
    }

    private static Map<String, String> versions(String common, String handler, String http) {
        Map<String, String> versions = new LinkedHashMap<>();
        versions.put("netty-common", common);
        versions.put("netty-handler", handler);
        versions.put("netty-codec-http", http);
        return versions;
    }

    private static List<String> warningsFrom(Map<String, String> versions) {
        try (LogCaptor logCaptor = LogCaptor.create(Level.WARN)) {
            new NettyVersionChecker(() -> versions).check();
            return warnings(logCaptor);
        }
    }

    private static List<String> warnings(LogCaptor logCaptor) {
        return logCaptor.loggedEvents().stream()
                        .filter(e -> e.getLevel() == Level.WARN)
                        .filter(e -> e.getLoggerName().equals(NettyVersionChecker.class.getName()))
                        .map(LogEvent::getMessage)
                        .map(m -> m.getFormattedMessage())
                        .collect(Collectors.toList());
    }
}
