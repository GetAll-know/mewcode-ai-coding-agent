package com.codepilot.runtime.plugin.builtin;

import com.codepilot.runtime.plugin.*;
import com.codepilot.skill.provider.FileSystemSkillProvider;
import com.codepilot.skill.provider.SkillProvider;
import com.codepilot.skill.provider.VersionedSkillProvider;
import com.codepilot.evolution.canary.CanaryConfig;
import com.codepilot.evolution.version.SkillVersionStore;

import java.util.Set;

public final class SkillCatalogPlugin implements CodePilotPlugin {
    private final String workDir;
    private final SkillVersionStore versions;
    private final CanaryConfig canary;
    public SkillCatalogPlugin(String workDir) { this(workDir, null, null); }
    public SkillCatalogPlugin(String workDir, SkillVersionStore versions, CanaryConfig canary) {
        this.workDir = workDir; this.versions=versions; this.canary=canary;
    }
    public PluginDescriptor descriptor() { return new PluginDescriptor("skill-catalog", "1.0.0", Set.of(), Set.of(), Set.of(ScopeType.GLOBAL, ScopeType.PROFILE), Void.class); }
    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(new CapabilityOffer(CapabilityKey.of(SkillProvider.class), "1.0.0", true)), Set.of()));
    }
    public Registration mount(PluginContext context) {
        SkillProvider provider = new FileSystemSkillProvider(workDir);
        if (versions != null) provider = new VersionedSkillProvider(provider, versions, canary);
        context.registerSingleton(SkillProvider.class, provider);
        return Registration.noop();
    }
}
