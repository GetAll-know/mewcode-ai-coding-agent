package com.codepilot.memory.v2.maintenance;

import com.codepilot.memory.v2.api.MemoryRecord;
import com.codepilot.memory.v2.api.MemoryScope;
import com.codepilot.memory.v2.api.MemoryType;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/** Versioned, deterministic rules used to decide whether a memory may be archived. */
public final class LifecyclePolicy {
    private final String version;
    private final Map<MemoryType, TypeRule> rules;

    public LifecyclePolicy(String version, Map<MemoryType, TypeRule> rules) {
        if (version == null || version.isBlank()) throw new IllegalArgumentException("version is required");
        Objects.requireNonNull(rules, "rules");
        EnumMap<MemoryType, TypeRule> copy = new EnumMap<>(MemoryType.class);
        for (MemoryType type : MemoryType.values()) {
            TypeRule rule = rules.get(type);
            if (rule == null) throw new IllegalArgumentException("missing lifecycle rule for " + type);
            copy.put(type, rule);
        }
        this.version = version;
        this.rules = Map.copyOf(copy);
    }

    public static LifecyclePolicy defaults(Duration episodeRetention) {
        Objects.requireNonNull(episodeRetention, "episodeRetention");
        EnumMap<MemoryType, TypeRule> rules = new EnumMap<>(MemoryType.class);
        rules.put(MemoryType.PREFERENCE, TypeRule.expiryOnly(Duration.ofDays(365)));
        rules.put(MemoryType.CONSTRAINT, TypeRule.expiryOnly(Duration.ofDays(365)));
        rules.put(MemoryType.DECISION, TypeRule.expiryOnly(Duration.ofDays(365)));
        rules.put(MemoryType.FACT, TypeRule.expiryOnly(Duration.ofDays(180)));
        rules.put(MemoryType.FEEDBACK, TypeRule.expiryOnly(Duration.ofDays(90)));
        rules.put(MemoryType.EPISODE, new TypeRule(episodeRetention, true,
                episodeRetention, 0.25));
        return new LifecyclePolicy("lifecycle-v1", rules);
    }

    public String version() { return version; }
    public TypeRule ruleFor(MemoryType type) { return rules.get(Objects.requireNonNull(type, "type")); }
    public Map<MemoryType, TypeRule> rules() { return rules; }

    /** Explicit user hard preferences and identity facts require correction, not automatic archival. */
    public boolean isProtected(MemoryRecord record) {
        if (record.scope() != MemoryScope.USER) return false;
        if (record.type() == MemoryType.PREFERENCE) {
            return truthy(record.metadata().get("hardPreference"))
                    || "HARD".equalsIgnoreCase(record.metadata().getOrDefault("preferenceStrength", ""));
        }
        if (record.type() == MemoryType.FACT) {
            String category = record.metadata().getOrDefault("category", "");
            return "IDENTITY".equalsIgnoreCase(category) || truthy(record.metadata().get("identity"));
        }
        return false;
    }

    private static boolean truthy(String value) {
        return "true".equalsIgnoreCase(value) || "yes".equalsIgnoreCase(value);
    }

    public record TypeRule(Duration inactiveAfter, boolean archiveAtValidUntil,
                           Duration decayHalfLife, Double archiveBelowHealth) {
        public TypeRule {
            if (inactiveAfter != null && (inactiveAfter.isZero() || inactiveAfter.isNegative())) {
                throw new IllegalArgumentException("inactiveAfter must be positive when present");
            }
            if (decayHalfLife == null || decayHalfLife.isZero() || decayHalfLife.isNegative()) {
                throw new IllegalArgumentException("decayHalfLife must be positive");
            }
            if (archiveBelowHealth != null && (!Double.isFinite(archiveBelowHealth)
                    || archiveBelowHealth < 0 || archiveBelowHealth > 1)) {
                throw new IllegalArgumentException("archiveBelowHealth must be between zero and one");
            }
        }

        public static TypeRule expiryOnly(Duration decayHalfLife) {
            return new TypeRule(null, true, decayHalfLife, null);
        }
    }
}
