package com.codepilot.runtime.plugin;

public interface CodePilotPlugin {
    PluginDescriptor descriptor();

    /** New capability contract; old plugins are adapted without source changes. */
    default CapabilityManifest capabilities() {
        return CapabilityManifest.legacy(descriptor());
    }

    /** Allows configuration-dependent offers while preserving existing plugins unchanged. */
    default CapabilityManifest capabilities(Object config) {
        return capabilities();
    }

    /** Optional capability-owned cancellation used after a bounded quiesce timeout. */
    default CapabilityCancellationStrategy cancellationStrategy(CapabilityKey key) {
        return CapabilityCancellationStrategy.noop();
    }

    Registration mount(PluginContext context) throws Exception;
}
