package com.mewcode.runtime.plugin.builtin;

import com.mewcode.permission.PermissionChecker;
import com.mewcode.permission.PermissionMode;
import com.mewcode.runtime.plugin.*;

import java.nio.file.Path;
import java.util.Set;

public final class PermissionPlugin implements MewCodePlugin {
    private final Path workDir;
    private final PermissionMode mode;
    private final com.mewcode.runtime.spi.PluginPermissionPolicy pluginPolicy;
    public PermissionPlugin(Path workDir, PermissionMode mode) {
        this(workDir, mode, com.mewcode.runtime.spi.PluginPermissionPolicy.trustedDefaults());
    }
    public PermissionPlugin(Path workDir, PermissionMode mode,
                            com.mewcode.runtime.spi.PluginPermissionPolicy pluginPolicy) {
        this.workDir = workDir; this.mode = mode == null ? PermissionMode.DEFAULT : mode;
        this.pluginPolicy = java.util.Objects.requireNonNull(pluginPolicy, "pluginPolicy");
    }
    public PluginDescriptor descriptor() { return new PluginDescriptor("permission", "1.0.0", Set.of(), Set.of(), Set.of(ScopeType.GLOBAL, ScopeType.PROFILE, ScopeType.AGENT), Void.class); }
    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(
                        new CapabilityOffer(CapabilityKey.of(PermissionChecker.class), "1.0.0", true),
                        new CapabilityOffer(CapabilityKey.of(com.mewcode.runtime.spi.PluginPermissionPolicy.class), "1.0.0", true)), Set.of()));
    }
    public Registration mount(PluginContext context) {
        context.registerSingleton(PermissionChecker.class, new PermissionChecker(mode, workDir));
        context.registerSingleton(com.mewcode.runtime.spi.PluginPermissionPolicy.class, pluginPolicy);
        return Registration.noop();
    }
}
