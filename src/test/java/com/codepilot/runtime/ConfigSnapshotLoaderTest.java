package com.codepilot.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ConfigSnapshotLoaderTest {
    @TempDir Path temp;

    @Test
    void omittedMemorySectionUsesMemoryDefaults() throws Exception {
        Path file = temp.resolve("other-settings.yaml");
        Files.writeString(file, "skillEvolution:\n  enabled: false\n");

        assertEquals(com.codepilot.memory.v2.MemoryConfig.defaults(),
                ConfigSnapshotLoader.load(file).memory());
    }

    @Test
    void validatesExternalEvolutionConfiguration() throws Exception {
        Path file = temp.resolve("runtime.yaml");
        Files.writeString(file, "skillEvolution:\n  enabled: true\n  autoGenerate: true\n  autoCanary: true\n  userOptOut: true\n  workerCount: 2\n  retryBackoff: PT1S\n  canaryProbability: 0.5\n  canaryMinSamplesPerLane: 4\n  canaryObservationWindow: PT12H\n  maxTrajectoryEvents: 2500\n  rawTrajectoryRetentionDays: 20\n  sanitizedTrajectoryRetentionDays: 10\n  candidateRetentionDays: 80\n  auditRetentionDays: 300\n");
        ConfigSnapshot snapshot = ConfigSnapshotLoader.load(file);
        assertTrue(snapshot.skillEvolution().enabled());
        assertEquals(2, snapshot.skillEvolution().workerCount());
        assertEquals(4, snapshot.skillEvolution().canaryMinSamplesPerLane());
        assertEquals(java.time.Duration.ofHours(12), snapshot.skillEvolution().canaryObservationWindow());
        assertTrue(snapshot.skillEvolution().userOptOut());
        assertEquals(2500, snapshot.skillEvolution().maxTrajectoryEvents());
        assertEquals(20, snapshot.skillEvolution().rawTrajectoryRetentionDays());
        assertEquals(10, snapshot.skillEvolution().sanitizedTrajectoryRetentionDays());
        assertEquals(80, snapshot.skillEvolution().candidateRetentionDays());
        assertEquals(300, snapshot.skillEvolution().auditRetentionDays());
        assertEquals(64, snapshot.fingerprint().length());
    }

    @Test
    void rejectsUnknownAndConflictingFields() throws Exception {
        Path unknown = temp.resolve("unknown.yaml");
        Files.writeString(unknown, "unexpected: true\n");
        assertThrows(IllegalArgumentException.class, () -> ConfigSnapshotLoader.load(unknown));
        Path conflict = temp.resolve("conflict.yaml");
        Files.writeString(conflict, "skillEvolution:\n  enabled: true\n  autoCanary: true\n");
        assertThrows(IllegalArgumentException.class, () -> ConfigSnapshotLoader.load(conflict));
        Path plugins = temp.resolve("plugins.yaml");
        Files.writeString(plugins, "plugins:\n  enabled: [memory]\n  disabled: [memory]\n");
        assertThrows(IllegalArgumentException.class, () -> ConfigSnapshotLoader.load(plugins));
        Path invalidCanary = temp.resolve("invalid-canary.yaml");
        Files.writeString(invalidCanary, "skillEvolution:\n  canaryMinSamplesPerLane: 0\n");
        assertThrows(IllegalArgumentException.class, () -> ConfigSnapshotLoader.load(invalidCanary));
        Path invalidLimit = temp.resolve("invalid-limit.yaml");
        Files.writeString(invalidLimit, "skillEvolution:\n  maxTrajectoryEvents: 0\n");
        assertThrows(IllegalArgumentException.class, () -> ConfigSnapshotLoader.load(invalidLimit));

        Path unknownMemory = temp.resolve("unknown-memory.yaml");
        Files.writeString(unknownMemory, "memory:\n  magicRecall: true\n");
        assertThrows(IllegalArgumentException.class, () -> ConfigSnapshotLoader.load(unknownMemory));

        Path invalidBudget = temp.resolve("invalid-memory-budget.yaml");
        Files.writeString(invalidBudget,
                "memory:\n  maxInjectedTokens: 100\n  fixedContextTokens: 101\n");
        assertThrows(IllegalArgumentException.class, () -> ConfigSnapshotLoader.load(invalidBudget));
    }

    @Test
    void loadsValidatedMemoryConfiguration() throws Exception {
        Path file = temp.resolve("memory.yaml");
        Files.writeString(file, """
                memory:
                  enabled: false
                  autoCapture: false
                  retrievalMode: hybrid
                  maxInjectedTokens: 1200
                  fixedContextTokens: 300
                  maxInjectedItems: 4
                  recallDeadline: PT0.2S
                  workerCount: 2
                  maxRetries: 1
                  retryBackoff: PT2S
                  episodeRetentionDays: 20
                  checkpointRetentionDays: 5
                  auditRetentionDays: 180
                """);
        var memory = ConfigSnapshotLoader.load(file).memory();
        assertFalse(memory.enabled());
        assertFalse(memory.autoCapture());
        assertEquals(com.codepilot.memory.v2.MemoryConfig.RetrievalMode.HYBRID,
                memory.retrievalMode());
        assertEquals(900, memory.recalledContextTokens());
        assertEquals(java.time.Duration.ofMillis(200), memory.recallDeadline());
    }

    @Test
    void loadsAndValidatesDynamicPluginRetryPolicy() throws Exception {
        Path file = temp.resolve("plugin-retry.yaml");
        Files.writeString(file, """
                plugins:
                  dynamicEnabled: true
                  dynamicQuiesceTimeout: PT0.5S
                  dynamicMaxReconciliationActions: 64
                  providerPreferences:
                    "java.lang.Runnable": [first, second]
                  dynamicRetryMaxRetries: 4
                  dynamicRetryInitialBackoff: PT0.1S
                  dynamicRetryMaxBackoff: PT2S
                  dynamicRetryTotalTimeout: PT20S
                """);
        var settings = ConfigSnapshotLoader.load(file).plugins();
        var runtime = com.codepilot.runtime.plugin.DynamicPluginRuntimeConfig.fromSettings(settings);
        var policy = com.codepilot.runtime.plugin.DynamicPluginRetryPolicy.fromSettings(settings);
        assertTrue(runtime.enabled());
        assertEquals(java.time.Duration.ofMillis(500), runtime.quiesceTimeout());
        assertEquals(64, runtime.maxReconciliationActions());
        assertEquals(java.util.List.of("first", "second"),
                runtime.providerPreferences().get("java.lang.Runnable"));
        assertEquals(4, policy.maxRetries());
        assertEquals(java.time.Duration.ofMillis(100), policy.initialBackoff());
        assertEquals(java.time.Duration.ofSeconds(2), policy.maxBackoff());
        assertEquals(java.time.Duration.ofSeconds(20), policy.totalTimeout());

        Path invalid = temp.resolve("invalid-plugin-retry.yaml");
        Files.writeString(invalid, """
                plugins:
                  dynamicRetryInitialBackoff: PT2S
                  dynamicRetryMaxBackoff: PT1S
                """);
        assertThrows(IllegalArgumentException.class, () -> ConfigSnapshotLoader.load(invalid));
        assertFalse(com.codepilot.runtime.plugin.DynamicPluginRuntimeConfig
                .fromSettings(java.util.Map.of()).enabled());
    }
}
