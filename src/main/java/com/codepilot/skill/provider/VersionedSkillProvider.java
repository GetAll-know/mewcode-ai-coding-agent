package com.codepilot.skill.provider;

import com.codepilot.evolution.activation.SkillActivationResolver;
import com.codepilot.evolution.canary.CanaryConfig;
import com.codepilot.evolution.canary.CanaryRoute;
import com.codepilot.evolution.version.SkillVersionStore;
import com.codepilot.skill.SkillCatalog;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Routes each invocation to an immutable main/staging/pinned Skill version. */
public final class VersionedSkillProvider implements SkillProvider {
    public record Resolution(SkillCatalog.Skill skill, SkillDescriptor descriptor, CanaryRoute route) { }
    private final SkillProvider base;
    private final SkillVersionStore versions;
    private final SkillActivationResolver resolver;
    private final CanaryConfig canary;

    public VersionedSkillProvider(SkillProvider base, SkillVersionStore versions, CanaryConfig canary) {
        this.base=base; this.versions=versions; this.canary=canary == null ? CanaryConfig.defaults() : canary;
        this.resolver=new SkillActivationResolver();
    }
    public Resolution resolve(String sessionId, String name, String manualOverride) {
        try {
            var manifest=versions.manifest(name);
            if (manifest.main() == null && manifest.pinned() == null) return baseResolution(name);
            CanaryRoute route=resolver.resolve(sessionId,manifest,canary,manualOverride);
            if (route.versionId() == null) throw new IllegalStateException("skill unavailable: "+route.reason());
            var skill=SkillCatalog.loadDirectory(versions.versionDirectory(name,route.versionId()));
            var descriptor=new SkillDescriptor(name,skill.meta().description(),skill.meta().mode(),
                    skill.meta().allowedTools(),"evolution/"+route.lane().name().toLowerCase(),new SkillVersionRef(route.versionId()));
            return new Resolution(skill,descriptor,route);
        } catch (RuntimeException failure) { throw failure; }
          catch (Exception failure) { throw new IllegalStateException("cannot resolve skill version: "+name,failure); }
    }
    private Resolution baseResolution(String name) {
        SkillCatalog.Skill skill=base.load(name).orElseThrow(() -> new IllegalArgumentException("skill not found: "+name));
        SkillDescriptor descriptor=base.list().stream().filter(item -> item.name().equals(name)).findFirst().orElseThrow();
        return new Resolution(skill,descriptor,new CanaryRoute(descriptor.version().value(),CanaryRoute.Lane.MAIN,"catalog version"));
    }
    public List<SkillDescriptor> list(){ return base.list(); }
    public Optional<SkillCatalog.Skill> load(String name){ return base.load(name); }
    public String source(String name){ return base.source(name); }
    public Map<String,String> errors(){ return base.errors(); }
    public void reload(){ base.reload(); }
}
