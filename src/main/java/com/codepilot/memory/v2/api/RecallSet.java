package com.codepilot.memory.v2.api;

import java.util.List;

public record RecallSet(List<RecalledMemory> fixed, List<RecalledMemory> recalled,
                        int tokenCount, String policyVersion, String degradedReason) {
    public RecallSet {
        fixed = fixed == null ? List.of() : List.copyOf(fixed);
        recalled = recalled == null ? List.of() : List.copyOf(recalled);
        if (tokenCount < 0) throw new IllegalArgumentException("tokenCount must be non-negative");
        policyVersion = policyVersion == null ? "" : policyVersion;
        degradedReason = degradedReason == null ? "" : degradedReason;
    }

    public boolean degraded() { return !degradedReason.isBlank(); }
    public static RecallSet empty(String policyVersion) {
        return new RecallSet(List.of(), List.of(), 0, policyVersion, "");
    }
}
