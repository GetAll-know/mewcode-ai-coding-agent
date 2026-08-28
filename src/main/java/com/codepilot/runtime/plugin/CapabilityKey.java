package com.codepilot.runtime.plugin;

import java.util.Objects;

/** Stable capability contract and optional provider qualifier. */
public record CapabilityKey(Class<?> contract, String qualifier) {
    public CapabilityKey {
        Objects.requireNonNull(contract, "contract");
        if (contract.isPrimitive() || contract.isArray()) {
            throw new IllegalArgumentException("capability contract must be a reference type");
        }
        qualifier = qualifier == null ? "" : qualifier.trim();
    }

    public static CapabilityKey of(Class<?> contract) {
        return new CapabilityKey(contract, "");
    }

    /** Stable, implementation-free name suitable for diagnostics and presentation. */
    public String displayName() {
        if (contract == LegacyPluginPresence.class) return "plugin:" + qualifier;
        return contract.getName() + (qualifier.isBlank() ? "" : "/" + qualifier);
    }
}
