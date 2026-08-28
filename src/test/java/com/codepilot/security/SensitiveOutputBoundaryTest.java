package com.codepilot.security;

import com.codepilot.runtime.plugin.PluginState;
import com.codepilot.telemetry.EvolutionRuntimeEvent;
import com.codepilot.telemetry.PluginLifecycleEvent;
import com.codepilot.telemetry.TelemetryCollector;
import com.codepilot.tool.ToolResult;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class SensitiveOutputBoundaryTest {
    private static final String SECRET = "api_key=sk-1234567890abcdefghijkl";

    @Test
    void errorsMetricsAndLifecycleDiagnosticsNeverRetainSensitiveValues() {
        String input = SECRET + " Bearer abcdefghijklmnop jdbc:postgresql://user:pass@db/app "
                + "C:\\Users\\alice\\private\\config user@example.com 13812345678";

        assertRedacted(SensitiveText.error(new IllegalStateException(input)));
        assertRedacted(ToolResult.error(input).output());
        assertRedacted(new PluginLifecycleEvent(1, "plugin", PluginState.FAILED, input).failureReason());
        assertRedacted(new EvolutionRuntimeEvent(1, "profile", "agent", "session", "job", "version",
                "phase", "failed", input).detail());

        var collector = new TelemetryCollector();
        collector.accept(new PluginLifecycleEvent(1, "plugin", PluginState.FAILED, input));
        collector.accept(new EvolutionRuntimeEvent(1, "profile", "agent", "session", "job", "version",
                "phase", "failed", input));
        assertRedacted(collector.snapshot().diagnostics().toString());
    }

    @Test
    void productionLoggingAndTopLevelErrorEventsDoNotAppendRawExceptionMessages() throws Exception {
        var violations = new ArrayList<String>();
        try (var paths = Files.walk(Path.of("src/main/java"))) {
            for (Path path : paths.filter(value -> value.toString().endsWith(".java")).toList()) {
                int line = 0;
                for (String source : Files.readAllLines(path)) {
                    line++;
                    boolean outputBoundary = source.contains("log.") || source.contains("LOG.")
                            || source.contains("System.err") || source.contains("ErrorEvent(");
                    if (outputBoundary && source.contains(".getMessage()"))
                        violations.add(path + ":" + line);
                }
            }
        }
        assertTrue(violations.isEmpty(), "raw exception messages at output boundaries: " + violations);
    }

    private static void assertRedacted(String value) {
        assertFalse(value.contains("sk-123"));
        assertFalse(value.contains("user:pass"));
        assertFalse(value.contains("alice"));
        assertFalse(value.contains("user@example.com"));
        assertFalse(value.contains("13812345678"));
        assertTrue(value.contains("[REDACTED]"));
    }
}
