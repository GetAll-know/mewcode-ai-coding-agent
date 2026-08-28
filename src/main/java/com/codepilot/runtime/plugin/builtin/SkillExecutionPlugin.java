package com.codepilot.runtime.plugin.builtin;

import com.codepilot.evolution.activation.OutcomeRecorder;
import com.codepilot.runtime.plugin.*;
import com.codepilot.runtime.spi.SessionFactory;
import com.codepilot.runtime.spi.SkillExecutionService;
import com.codepilot.session.event.EventTypes;
import com.codepilot.skill.SkillExecutor;
import com.codepilot.skill.provider.SkillDescriptor;
import com.codepilot.skill.provider.SkillProvider;
import com.codepilot.skill.provider.VersionedSkillProvider;

import java.util.Map;
import java.util.Set;

/** Resolves and executes Skills without exposing provider implementations to the UI. */
public final class SkillExecutionPlugin implements CodePilotPlugin {
    @Override
    public PluginDescriptor descriptor() {
        return new PluginDescriptor("skill-execution", "1.0.0",
                Set.of(), Set.of(),
                Set.of(ScopeType.GLOBAL, ScopeType.PROFILE, ScopeType.AGENT), Void.class);
    }

    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(new CapabilityOffer(
                        CapabilityKey.of(SkillExecutionService.class), "1.0.0", true)), Set.of(
                        CapabilityRequirement.required(CapabilityKey.of(SkillProvider.class)),
                        CapabilityRequirement.required(CapabilityKey.of(SessionFactory.class)))));
    }

    @Override
    public Registration mount(PluginContext context) {
        SkillProvider provider = context.findSingleton(SkillProvider.class).orElseThrow();
        SessionFactory sessions = context.findSingleton(SessionFactory.class).orElseThrow();
        SkillExecutionService service = new SkillExecutionService() {
            @Override
            public java.util.List<SkillView> list() {
                return provider.list().stream().map(value -> new SkillView(value.name(),
                        value.description(), value.mode(), value.version().value())).toList();
            }

            @Override
            public ExecutionResult execute(String name, String arguments, String sessionId,
                                           com.codepilot.skill.SkillHost inlineHost,
                                           com.codepilot.skill.SkillForkHost forkHost) {
                var resolved = resolve(provider, name, sessionId);
                var outcomes = OutcomeRecorder.forSession(sessionId, outcome -> {
                    var recorder = sessions.current(sessionId).orElseThrow(() ->
                            new IllegalStateException("session is not open: " + sessionId));
                    try {
                        recorder.record(EventTypes.SKILL_OUTCOME, true, Map.of(
                                "skill", outcome.skillName(), "version", outcome.versionId(),
                                "route", outcome.route(), "success", outcome.success(),
                                "failure_class", outcome.failureClass(),
                                "latency_ms", outcome.latencyMillis()));
                    } catch (Exception failure) {
                        throw new IllegalStateException("cannot record Skill outcome", failure);
                    }
                });
                String output;
                if ("fork".equals(resolved.skill().meta().mode())) {
                    if (forkHost == null) throw new IllegalStateException("fork Skill requires a fork host");
                    output = SkillExecutor.executeFork(resolved.skill(), arguments, forkHost,
                            resolved.descriptor(), outcomes);
                } else {
                    if (inlineHost == null) throw new IllegalStateException("inline Skill requires a host");
                    output = SkillExecutor.executeInline(resolved.skill(), arguments, inlineHost,
                            resolved.descriptor(), outcomes);
                }
                return new ExecutionResult(name, resolved.skill().meta().mode(), output);
            }
        };
        return context.registerSingleton(SkillExecutionService.class, service);
    }

    private static Resolved resolve(SkillProvider provider, String name, String sessionId) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("skill name is required");
        if (sessionId == null || sessionId.isBlank()) throw new IllegalArgumentException("session id is required");
        if (provider instanceof VersionedSkillProvider versioned) {
            var resolution = versioned.resolve(sessionId, name, null);
            return new Resolved(resolution.skill(), resolution.descriptor());
        }
        var skill = provider.load(name).orElseThrow(() ->
                new IllegalArgumentException("skill not found: " + name));
        SkillDescriptor descriptor = provider.list().stream()
                .filter(value -> value.name().equals(name)).findFirst().orElseThrow();
        return new Resolved(skill, descriptor);
    }

    private record Resolved(com.codepilot.skill.SkillCatalog.Skill skill,
                            SkillDescriptor descriptor) { }
}
