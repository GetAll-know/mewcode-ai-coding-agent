package com.codepilot.runtime.plugin;

import java.util.Objects;

/** Immutable description of one active capability provider in a registry snapshot. */
public record CapabilityProvider(String pluginId, String pluginVersion,
                                 CapabilityOffer offer, long activationGeneration,
                                 ServiceScope scope) {
    public CapabilityProvider {
        if (pluginId == null || pluginId.isBlank()) throw new IllegalArgumentException("plugin id is required");
        pluginVersion = CapabilityVersion.require(pluginVersion, "plugin version");
        Objects.requireNonNull(offer, "offer");
        if (activationGeneration < 1) throw new IllegalArgumentException("activation generation must be positive");
        Objects.requireNonNull(scope, "scope");
    }
}
