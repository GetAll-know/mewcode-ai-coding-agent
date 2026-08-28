package com.codepilot.runtime;

import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.memory.v2.MemoryConfig;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/** Loads the runtime section without silently accepting misspelled business settings. */
public final class ConfigSnapshotLoader {
    private ConfigSnapshotLoader() { }

    public static ConfigSnapshot load(Path path) throws Exception {
        if (path == null || !Files.isRegularFile(path)) throw new IllegalArgumentException("config file not found: " + path);
        Object root = new Yaml().load(Files.readString(path));
        if (!(root instanceof Map<?, ?> values)) throw new IllegalArgumentException("configuration root must be a mapping");
        for (Object key : values.keySet()) {
            if (!"plugins".equals(String.valueOf(key))
                    && !"skillEvolution".equals(String.valueOf(key))
                    && !"memory".equals(String.valueOf(key)))
                throw new IllegalArgumentException("unknown configuration field: " + key);
        }
        Map<String, Object> plugins = map(values.get("plugins"), "plugins");
        for (Object key : plugins.keySet()) {
            if (!SetOf.PLUGIN_FIELDS.contains(String.valueOf(key))) throw new IllegalArgumentException("unknown plugins field: " + key);
        }
        Object discovery = plugins.get("discovery");
        if (discovery != null && !"explicit-and-trusted-serviceloader".equals(discovery))
            throw new IllegalArgumentException("unsupported plugin discovery mode: " + discovery);
        var enabledPlugins = stringSet(plugins.get("enabled"), "plugins.enabled");
        var disabledPlugins = stringSet(plugins.get("disabled"), "plugins.disabled");
        var overlap = new java.util.LinkedHashSet<>(enabledPlugins);
        overlap.retainAll(disabledPlugins);
        if (!overlap.isEmpty()) throw new IllegalArgumentException("plugins cannot be both enabled and disabled: " + overlap);
        com.codepilot.runtime.plugin.DynamicPluginRuntimeConfig.fromSettings(plugins);
        Map<String, Object> evolution = map(values.get("skillEvolution"), "skillEvolution");
        for (Object key : evolution.keySet()) {
            if (!SetOf.ALLOWED.contains(String.valueOf(key))) throw new IllegalArgumentException("unknown skillEvolution field: " + key);
        }
        boolean enabled = bool(evolution, "enabled", false);
        boolean autoGenerate = bool(evolution, "autoGenerate", false);
        boolean autoCanary = bool(evolution, "autoCanary", false);
        boolean allowLossy = bool(evolution, "allowLossy", false);
        boolean userOptOut = bool(evolution, "userOptOut", false);
        boolean projectOptOut = bool(evolution, "projectOptOut", false);
        int workerCount = integer(evolution, "workerCount", 1);
        int maxRetries = integer(evolution, "maxRetries", 3);
        int minQuality = integer(evolution, "minQualityScore", 7);
        int minValidation = integer(evolution, "minValidationScore", 10);
        double probability = number(evolution, "canaryProbability", .20);
        int canaryMinSamples = integer(evolution, "canaryMinSamplesPerLane", 10);
        Duration canaryWindow = Duration.parse(string(evolution, "canaryObservationWindow", "P7D"));
        int retention = integer(evolution, "retentionDays", 30);
        int rawRetention = integer(evolution, "rawTrajectoryRetentionDays", retention);
        int sanitizedRetention = integer(evolution, "sanitizedTrajectoryRetentionDays", 14);
        int candidateRetention = integer(evolution, "candidateRetentionDays", 90);
        int auditRetention = integer(evolution, "auditRetentionDays", 365);
        int maxTrajectoryEvents = integer(evolution, "maxTrajectoryEvents", 10_000);
        Duration backoff = Duration.parse(string(evolution, "retryBackoff", "PT30S"));
        var config = new SkillEvolutionConfig(enabled, autoGenerate, autoCanary, allowLossy,
                maxRetries, minQuality, minValidation, probability, workerCount, backoff, retention,
                canaryMinSamples, canaryWindow, userOptOut, projectOptOut, maxTrajectoryEvents,
                rawRetention, sanitizedRetention, candidateRetention, auditRetention);
        Map<String, Object> memoryValues = map(values.get("memory"), "memory");
        for (Object key : memoryValues.keySet()) {
            if (!SetOf.MEMORY_FIELDS.contains(String.valueOf(key))) {
                throw new IllegalArgumentException("unknown memory field: " + key);
            }
        }
        MemoryConfig memoryDefaults = MemoryConfig.defaults();
        var memory = new MemoryConfig(
                bool(memoryValues, "enabled", memoryDefaults.enabled()),
                bool(memoryValues, "autoCapture", memoryDefaults.autoCapture()),
                bool(memoryValues, "autoActivateProjectDecisions",
                        memoryDefaults.autoActivateProjectDecisions()),
                bool(memoryValues, "requireConfirmationForUserMemory",
                        memoryDefaults.requireConfirmationForUserMemory()),
                retrievalMode(memoryValues.get("retrievalMode"), memoryDefaults.retrievalMode()),
                integer(memoryValues, "maxInjectedTokens", memoryDefaults.maxInjectedTokens()),
                integer(memoryValues, "maxInjectedItems", memoryDefaults.maxInjectedItems()),
                integer(memoryValues, "fixedContextTokens", memoryDefaults.fixedContextTokens()),
                duration(memoryValues, "recallDeadline", memoryDefaults.recallDeadline()),
                integer(memoryValues, "workerCount", memoryDefaults.workerCount()),
                integer(memoryValues, "maxRetries", memoryDefaults.maxRetries()),
                duration(memoryValues, "retryBackoff", memoryDefaults.retryBackoff()),
                integer(memoryValues, "episodeRetentionDays", memoryDefaults.episodeRetentionDays()),
                integer(memoryValues, "checkpointRetentionDays", memoryDefaults.checkpointRetentionDays()),
                integer(memoryValues, "auditRetentionDays", memoryDefaults.auditRetentionDays()),
                bool(memoryValues, "modelRerankEnabled", memoryDefaults.modelRerankEnabled()),
                bool(memoryValues, "encryptedSensitiveMemoryEnabled",
                        memoryDefaults.encryptedSensitiveMemoryEnabled()),
                bool(memoryValues, "worktreeMemoryIsolation", memoryDefaults.worktreeMemoryIsolation()));
        return new ConfigSnapshot(plugins, config, memory, path.toAbsolutePath().toString(), null);
    }

    private static Map<String, Object> map(Object value, String name) {
        if (value == null) return Map.of();
        if (!(value instanceof Map<?, ?> map)) throw new IllegalArgumentException(name + " must be a mapping");
        var result = new LinkedHashMap<String, Object>();
        map.forEach((key, item) -> result.put(String.valueOf(key), item));
        return result;
    }
    private static boolean bool(Map<String,Object> m, String key, boolean fallback) { Object v=m.get(key); return v==null?fallback: v instanceof Boolean b?b:fail(key); }
    private static int integer(Map<String,Object> m, String key, int fallback) { Object v=m.get(key); return v==null?fallback: v instanceof Number n && n.doubleValue()==n.intValue()?n.intValue():fail(key); }
    private static double number(Map<String,Object> m, String key, double fallback) { Object v=m.get(key); return v==null?fallback: v instanceof Number n?n.doubleValue():fail(key); }
    private static String string(Map<String,Object> m, String key, String fallback) { Object v=m.get(key); return v==null?fallback: v instanceof String s?s:fail(key); }
    private static Duration duration(Map<String, Object> values, String key, Duration fallback) {
        String raw = string(values, key, fallback.toString());
        try { return Duration.parse(raw); }
        catch (Exception failure) { throw new IllegalArgumentException("invalid memory field: " + key, failure); }
    }
    private static MemoryConfig.RetrievalMode retrievalMode(
            Object value, MemoryConfig.RetrievalMode fallback) {
        if (value == null) return fallback;
        if (!(value instanceof String text)) throw new IllegalArgumentException("invalid memory field: retrievalMode");
        return switch (text.toLowerCase(java.util.Locale.ROOT)) {
            case "lexical" -> MemoryConfig.RetrievalMode.LEXICAL;
            case "hybrid" -> MemoryConfig.RetrievalMode.HYBRID;
            default -> throw new IllegalArgumentException("invalid memory field: retrievalMode");
        };
    }
    private static java.util.Set<String> stringSet(Object value, String name) {
        if (value == null) return java.util.Set.of();
        if (!(value instanceof java.util.Collection<?> values)) throw new IllegalArgumentException(name + " must be a list");
        var result = new java.util.LinkedHashSet<String>();
        for (Object item : values) {
            if (!(item instanceof String text) || text.isBlank()) throw new IllegalArgumentException(name + " contains an invalid plugin id");
            result.add(text);
        }
        return java.util.Set.copyOf(result);
    }
    private static <T> T fail(String key) { throw new IllegalArgumentException("invalid skillEvolution field: " + key); }
    private static final class SetOf {
        static final java.util.Set<String> PLUGIN_FIELDS = java.util.Set.of(
                "discovery", "enabled", "disabled",
                "dynamicEnabled", "dynamicQuiesceTimeout",
                "dynamicMaxReconciliationActions", "providerPreferences",
                "dynamicRetryMaxRetries", "dynamicRetryInitialBackoff",
                "dynamicRetryMaxBackoff", "dynamicRetryTotalTimeout");
        static final java.util.Set<String> ALLOWED = java.util.Set.of("enabled","autoGenerate","autoCanary","allowLossy","userOptOut","projectOptOut","workerCount","maxRetries","retryBackoff","minQualityScore","minValidationScore","canaryProbability","canaryMinSamplesPerLane","canaryObservationWindow","retentionDays","maxTrajectoryEvents","rawTrajectoryRetentionDays","sanitizedTrajectoryRetentionDays","candidateRetentionDays","auditRetentionDays");
        static final java.util.Set<String> MEMORY_FIELDS = java.util.Set.of(
                "enabled", "autoCapture", "autoActivateProjectDecisions",
                "requireConfirmationForUserMemory", "retrievalMode", "maxInjectedTokens",
                "maxInjectedItems", "fixedContextTokens", "recallDeadline", "workerCount",
                "maxRetries", "retryBackoff", "episodeRetentionDays", "checkpointRetentionDays",
                "auditRetentionDays", "modelRerankEnabled", "encryptedSensitiveMemoryEnabled",
                "worktreeMemoryIsolation");
    }
}
