package com.codepilot.runtime.plugin;

import java.util.List;
import java.util.Objects;

/** Immutable metadata describing how one capability requirement is resolved. */
public record CapabilityBinding(CapabilityRequirement requirement,
                                CapabilityBindingState state,
                                List<CapabilityProvider> providers) {
    public CapabilityBinding {
        Objects.requireNonNull(requirement, "requirement");
        Objects.requireNonNull(state, "binding state");
        providers = providers == null ? List.of() : List.copyOf(providers);
        if (state == CapabilityBindingState.BOUND && providers.isEmpty()) {
            throw new IllegalArgumentException("bound capability requires a provider");
        }
    }
}
