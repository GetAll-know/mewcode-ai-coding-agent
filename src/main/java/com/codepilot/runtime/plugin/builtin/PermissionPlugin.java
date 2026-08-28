package com.codepilot.runtime.plugin.builtin;

import com.codepilot.permission.PermissionChecker;
import com.codepilot.permission.PermissionMode;
import com.codepilot.runtime.plugin.*;

import java.nio.file.Path;
import java.util.Set;

public final class PermissionPlugin implements CodePilotPlugin {
    private final Path workDir;
    private final PermissionMode mode;
    private final com.codepilot.runtime.spi.PluginPermissionPolicy pluginPolicy;
    public PermissionPlugin(Path workDir, PermissionMode mode) {
        this(workDir, mode, com.codepilot.runtime.spi.PluginPermissionPolicy.trustedDefaults());
    }
    public PermissionPlugin(Path workDir, PermissionMode mode,
                            com.codepilot.runtime.spi.PluginPermissionPolicy pluginPolicy) {
        this.workDir = workDir; this.mode = mode == null ? PermissionMode.DEFAULT : mode;
        this.pluginPolicy = java.util.Objects.requireNonNull(pluginPolicy, "pluginPolicy");
    }
    public PluginDescriptor descriptor() { return new PluginDescriptor("permission", "1.0.0", Set.of(), Set.of(), Set.of(ScopeType.GLOBAL, ScopeType.PROFILE, ScopeType.AGENT), Void.class); }
    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(
                        new CapabilityOffer(CapabilityKey.of(PermissionChecker.class), "1.0.0", true),
                        new CapabilityOffer(CapabilityKey.of(com.codepilot.runtime.spi.PluginPermissionPolicy.class), "1.0.0", true)), Set.of()));
    }
    public Registration mount(PluginContext context) {
        context.registerSingleton(PermissionChecker.class, new PermissionChecker(mode, workDir));
        context.registerSingleton(com.codepilot.runtime.spi.PluginPermissionPolicy.class, pluginPolicy);
        return Registration.noop();
    }
}
