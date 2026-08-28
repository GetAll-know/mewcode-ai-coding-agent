package com.codepilot.runtime.plugin;

/** Public no-arg fixture used to verify trusted ServiceLoader discovery. */
public final class ServiceLoadedPluginFixture implements CodePilotPlugin {
    @Override
    public PluginDescriptor descriptor() {
        return PluginDescriptor.of("service-loaded-test", "1.0.0");
    }

    @Override
    public Registration mount(PluginContext context) {
        return Registration.noop();
    }
}
