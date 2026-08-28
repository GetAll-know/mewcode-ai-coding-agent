package com.codepilot.runtime;

import com.codepilot.evolution.SkillEvolutionConfig;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConfigSnapshotRedactionTest {
    @Test
    void startupSummaryContainsFingerprintAndSafeControlsButNoValuesOrPath() {
        var snapshot = new ConfigSnapshot(
                Map.of("apiToken", "must-not-leak", "nested", Map.of("password", "hidden")),
                SkillEvolutionConfig.defaults(),
                "C:\\private\\project\\codepilot.yaml", "abc123");

        String summary = snapshot.redactedSummary();

        assertTrue(summary.contains("source=file"));
        assertTrue(summary.contains("pluginSettingCount=2"));
        assertTrue(summary.contains("fingerprint=abc123"));
        assertFalse(summary.contains("must-not-leak"));
        assertFalse(summary.contains("hidden"));
        assertFalse(summary.contains("private"));
        assertFalse(summary.contains("apiToken"));
    }
}
