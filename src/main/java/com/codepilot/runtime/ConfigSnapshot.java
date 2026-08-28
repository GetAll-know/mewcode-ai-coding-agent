package com.codepilot.runtime;

import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.memory.v2.MemoryConfig;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

/** Immutable, validated configuration used by a running application. */
public record ConfigSnapshot(Map<String, Object> plugins, SkillEvolutionConfig skillEvolution,
                             MemoryConfig memory, String source, String fingerprint) {
    public ConfigSnapshot {
        plugins = plugins == null ? Map.of() : Map.copyOf(plugins);
        skillEvolution = skillEvolution == null ? SkillEvolutionConfig.defaults() : skillEvolution;
        memory = memory == null ? MemoryConfig.defaults() : memory;
        source = source == null ? "defaults" : source;
        fingerprint = fingerprint == null || fingerprint.isBlank()
                ? fingerprintOf(plugins, skillEvolution, memory, source) : fingerprint;
    }

    public ConfigSnapshot(Map<String, Object> plugins, SkillEvolutionConfig skillEvolution,
                          String source, String fingerprint) {
        this(plugins, skillEvolution, MemoryConfig.defaults(), source, fingerprint);
    }

    public static ConfigSnapshot defaults() {
        return new ConfigSnapshot(Map.of(), SkillEvolutionConfig.defaults(), MemoryConfig.defaults(),
                "defaults", null);
    }

    /** Stable startup summary that deliberately excludes configuration values and paths. */
    public String redactedSummary() {
        return "source=" + sourceKind()
                + " pluginSettingCount=" + plugins.size()
                + " evolutionEnabled=" + skillEvolution.enabled()
                + " autoGenerate=" + skillEvolution.autoGenerate()
                + " autoCanary=" + skillEvolution.autoCanary()
                + " workerCount=" + skillEvolution.workerCount()
                + " memoryEnabled=" + memory.enabled()
                + " memoryAutoCapture=" + memory.autoCapture()
                + " memoryMaxTokens=" + memory.maxInjectedTokens()
                + " memoryMaxItems=" + memory.maxInjectedItems()
                + " fingerprint=" + fingerprint;
    }

    private String sourceKind() {
        if ("defaults".equals(source) || "profile-request".equals(source)) return source;
        return "file";
    }

    public static String fingerprintOf(Map<String, Object> plugins,
                                       SkillEvolutionConfig evolution, MemoryConfig memory,
                                       String source) {
        try {
            var orderedPlugins = new java.util.TreeMap<String, Object>();
            if (plugins != null) orderedPlugins.putAll(plugins);
            var bytes = (orderedPlugins + "|" + evolution + "|" + memory)
                    .getBytes(StandardCharsets.UTF_8);
            var digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            var out = new StringBuilder();
            for (byte value : digest) out.append(String.format("%02x", value));
            return out.toString();
        } catch (Exception e) {
            throw new IllegalStateException("cannot fingerprint configuration", e);
        }
    }

    public static String fingerprintOf(Map<String, Object> plugins,
                                       SkillEvolutionConfig evolution, String source) {
        return fingerprintOf(plugins, evolution, MemoryConfig.defaults(), source);
    }
}
