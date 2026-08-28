package com.codepilot.runtime.plugin;

import java.util.Objects;
import java.util.Set;

/** Low-sensitivity interface-level facts from the latest activation attempt. */
public record PluginActivationAudit(String pluginId, long activationGeneration,
                                    Set<CapabilityKey> registeredCapabilities,
                                    Set<String> serviceQueries) {
    public PluginActivationAudit {
        if (pluginId == null || pluginId.isBlank()) {
            throw new IllegalArgumentException("plugin id is required");
        }
        if (activationGeneration < 0) {
            throw new IllegalArgumentException("activation generation must be non-negative");
        }
        registeredCapabilities = registeredCapabilities == null
                ? Set.of() : Set.copyOf(registeredCapabilities);
        serviceQueries = serviceQueries == null ? Set.of() : Set.copyOf(serviceQueries);
        registeredCapabilities.forEach(key -> Objects.requireNonNull(key, "capability key"));
        if (serviceQueries.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException("service query must not be blank");
        }
    }
}
