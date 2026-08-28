package com.codepilot.runtime.plugin.builtin;

import com.codepilot.runtime.ConfigSnapshot;
import com.codepilot.runtime.plugin.*;

import java.util.Set;

/** Publishes the validated immutable configuration snapshot for one runtime scope. */
public final class ConfigurationPlugin implements CodePilotPlugin {
    private final ConfigSnapshot snapshot;

    public ConfigurationPlugin(ConfigSnapshot snapshot) {
        this.snapshot = java.util.Objects.requireNonNull(snapshot, "config snapshot");
    }

    @Override
    public PluginDescriptor descriptor() {
        return new PluginDescriptor("configuration", "1.0.0", Set.of(), Set.of(),
                Set.of(ScopeType.GLOBAL, ScopeType.PROFILE), Void.class);
    }

    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(new CapabilityOffer(
                        CapabilityKey.of(ConfigSnapshot.class), "1.0.0", true)), Set.of()));
    }

    @Override
    public Registration mount(PluginContext context) {
        return context.registerSingleton(ConfigSnapshot.class, snapshot);
    }
}
