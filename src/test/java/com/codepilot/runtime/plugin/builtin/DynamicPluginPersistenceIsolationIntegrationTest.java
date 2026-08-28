package com.codepilot.runtime.plugin.builtin;

import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.evolution.canary.CanaryConfig;
import com.codepilot.evolution.candidate.CandidateStore;
import com.codepilot.evolution.review.SkillReviewService;
import com.codepilot.evolution.synthesis.FactualStep;
import com.codepilot.evolution.synthesis.SkillArtifact;
import com.codepilot.evolution.version.SkillVersionStore;
import com.codepilot.memory.v2.MemoryConfig;
import com.codepilot.memory.v2.api.EvidenceRef;
import com.codepilot.memory.v2.api.EvidenceStatus;
import com.codepilot.memory.v2.api.MemoryFilter;
import com.codepilot.memory.v2.api.MemoryScope;
import com.codepilot.memory.v2.api.MemoryService;
import com.codepilot.memory.v2.api.MemoryType;
import com.codepilot.memory.v2.api.Sensitivity;
import com.codepilot.runtime.ConfigSnapshot;
import com.codepilot.runtime.plugin.CapabilityManifest;
import com.codepilot.runtime.plugin.DetachMode;
import com.codepilot.runtime.plugin.DynamicPluginManager;
import com.codepilot.runtime.plugin.CodePilotPlugin;
import com.codepilot.runtime.plugin.PluginContext;
import com.codepilot.runtime.plugin.PluginDescriptor;
import com.codepilot.runtime.plugin.PluginManager;
import com.codepilot.runtime.plugin.Registration;
import com.codepilot.runtime.plugin.RuntimeEventBus;
import com.codepilot.runtime.plugin.ScopeType;
import com.codepilot.runtime.plugin.ServiceRegistry;
import com.codepilot.runtime.plugin.ServiceScope;
import com.codepilot.runtime.spi.SessionFactory;
import com.codepilot.session.event.SessionEventRepository;
import com.codepilot.session.event.SessionHeader;
import com.codepilot.skill.provider.SkillProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class DynamicPluginPersistenceIsolationIntegrationTest {
    @TempDir Path temporary;

    @Test
    void coordinatorFailureDoesNotCorruptSessionMemoryOrSkillData() throws Exception {
        Path workDir = temporary.resolve("work");
        Path userRoot = temporary.resolve("user-memory");
        Path skillRoot = temporary.resolve("skill-versions");
        String oldUserRoot = System.getProperty("codepilot.memory.userRoot");
        System.setProperty("codepilot.memory.userRoot", userRoot.toString());
        try {
            MemoryConfig memoryConfig = enabledMemoryConfig();
            ServiceScope scope = ServiceScope.global("global")
                    .child("profile-persistence-failure", ScopeType.PROFILE);
            ServiceRegistry services = new ServiceRegistry();
            PluginManager manager = new PluginManager(services, new RuntimeEventBus(), scope);
            manager.mountAll(basePlugins(workDir, memoryConfig), Map.of("memory", memoryConfig));

            SessionFactory sessions = services.findSingleton(scope, SessionFactory.class)
                    .orElseThrow();
            var recorder = sessions.open("durable-session", false);
            recorder.sessionStarted(new SessionHeader(
                    1, workDir.toString(), 1, "", null, false));
            recorder.userMessage("preserve session after coordinator failure");
            recorder.flush();
            sessions.close("durable-session");
            var sessionBeforeFailure = SessionEventRepository.read(
                    workDir.toString(), "durable-session");

            String memoryScope = "profile:persistence-failure:user";
            MemoryService memory = services.findSingleton(scope, MemoryService.class)
                    .orElseThrow();
            memory.remember(new MemoryService.RememberCommand(
                    "coordinator-failure-memory", MemoryScope.USER, memoryScope,
                    MemoryType.CONSTRAINT, "Durable runtime rule",
                    "Preserve memory after coordinator failure", .9, null,
                    new EvidenceRef("coordinator-failure-evidence", "durable-session",
                            List.of(1L, 2L), "user", "v1", "", "hash",
                            EvidenceStatus.ACTIVE),
                    Sensitivity.INTERNAL, Map.of()));

            SkillArtifact skill = skillArtifact();
            var savedSkill = new SkillVersionStore(skillRoot).saveBaby(skill);

            CodePilotPlugin failingPlugin = new CodePilotPlugin() {
                @Override public PluginDescriptor descriptor() {
                    return PluginDescriptor.of("coordinator-failure", "1.0.0");
                }

                @Override public CapabilityManifest capabilities() {
                    return CapabilityManifest.empty();
                }

                @Override public Registration mount(PluginContext context) {
                    context.registerSingleton(FailedActivationMarker.class,
                            new FailedActivationMarker() { });
                    throw new IllegalStateException("injected coordinator failure");
                }
            };

            assertThrows(Exception.class,
                    () -> manager.dynamicPlugins().attach(failingPlugin, null));
            assertFalse(manager.dynamicPlugins().snapshot().plugins()
                    .containsKey("coordinator-failure"));
            assertTrue(services.findSingleton(scope, FailedActivationMarker.class).isEmpty());
            assertTrue(services.findSingleton(scope, SessionFactory.class).isPresent());
            assertTrue(services.findSingleton(scope, MemoryService.class).isPresent());
            manager.close();

            assertEquals(sessionBeforeFailure, SessionEventRepository.read(
                    workDir.toString(), "durable-session"));
            assertEquals(skill, new SkillVersionStore(skillRoot)
                    .verifyVersion(skill.name(), savedSkill.id()));

            ServiceRegistry recoveredServices = new ServiceRegistry();
            PluginManager recovered = new PluginManager(
                    recoveredServices, new RuntimeEventBus(), scope);
            recovered.mountAll(basePlugins(workDir, memoryConfig),
                    Map.of("memory", memoryConfig));
            var recoveredSession = recoveredServices.findSingleton(scope, SessionFactory.class)
                    .orElseThrow().open("durable-session", true);
            assertEquals(sessionBeforeFailure, recoveredSession.log().events());
            var recoveredMemory = recoveredServices.findSingleton(scope, MemoryService.class)
                    .orElseThrow().inspect(new MemoryFilter(
                            memoryScope, Set.of(), Set.of(), Set.of(), 10, ""));
            assertEquals(1, recoveredMemory.items().size());
            assertEquals("Preserve memory after coordinator failure",
                    recoveredMemory.items().getFirst().content());
            recovered.close();
        } finally {
            if (oldUserRoot == null) System.clearProperty("codepilot.memory.userRoot");
            else System.setProperty("codepilot.memory.userRoot", oldUserRoot);
        }
    }

    @Test
    void dynamicSkillCatalogDetachPreservesVersionsAndReviewState() throws Exception {
        Path skillRoot = temporary.resolve("reviewed-skill-versions");
        SkillVersionStore versions = new SkillVersionStore(skillRoot);
        var main = versions.saveBaby(skillArtifact(
                "main skill remains after dynamic detach"));
        var staging = versions.saveBaby(skillArtifact(
                "staging skill remains after dynamic detach"));
        var review = new SkillReviewService(
                new CandidateStore(temporary.resolve("review-candidates")), versions);
        review.promote("inspect-config", main.id(), SkillReviewService.Target.MAIN,
                true, "test", "main review");
        review.promote("inspect-config", staging.id(), SkillReviewService.Target.STAGING,
                true, "test", "staging review");
        review.pin("inspect-config", main.id(), true, "test");
        review.disable("inspect-config", true, true, "test");
        var manifestBeforeDetach = review.manifest("inspect-config");
        var historyBeforeDetach = review.history("inspect-config");

        ServiceRegistry services = new ServiceRegistry();
        ServiceScope scope = ServiceScope.global("global")
                .child("profile-skill-detach", ScopeType.PROFILE);
        DynamicPluginManager manager = new DynamicPluginManager(
                services, new RuntimeEventBus(), scope);
        manager.attach(new SkillCatalogPlugin(temporary.toString(), versions,
                CanaryConfig.defaults()), null);
        assertTrue(services.findSingleton(scope, SkillProvider.class).isPresent());

        manager.detach("skill-catalog", DetachMode.CASCADE);

        assertTrue(services.findSingleton(scope, SkillProvider.class).isEmpty());
        manager.close();
        SkillVersionStore recovered = new SkillVersionStore(skillRoot);
        assertEquals(skillArtifact("main skill remains after dynamic detach"),
                recovered.verifyVersion("inspect-config", main.id()));
        assertEquals(skillArtifact("staging skill remains after dynamic detach"),
                recovered.verifyVersion("inspect-config", staging.id()));
        assertEquals(manifestBeforeDetach, recovered.manifest("inspect-config"));
        assertEquals(historyBeforeDetach, recovered.decisions("inspect-config"));
    }

    private static List<CodePilotPlugin> basePlugins(Path workDir, MemoryConfig memoryConfig) {
        return List.of(new ConfigurationPlugin(new ConfigSnapshot(Map.of(),
                        SkillEvolutionConfig.defaults(), memoryConfig, "test", null)),
                new SessionPlugin(workDir.toString()), new MemoryPlugin(workDir, null));
    }

    private static MemoryConfig enabledMemoryConfig() {
        MemoryConfig value = MemoryConfig.defaults();
        return new MemoryConfig(true, false, value.autoActivateProjectDecisions(),
                value.requireConfirmationForUserMemory(), value.retrievalMode(),
                value.maxInjectedTokens(), value.maxInjectedItems(), value.fixedContextTokens(),
                value.recallDeadline(), value.workerCount(), value.maxRetries(), value.retryBackoff(),
                value.episodeRetentionDays(), value.checkpointRetentionDays(),
                value.auditRetentionDays(), value.modelRerankEnabled(),
                value.encryptedSensitiveMemoryEnabled(), value.worktreeMemoryIsolation());
    }

    private static SkillArtifact skillArtifact() {
        return skillArtifact("preserve skill after coordinator failure");
    }

    private static SkillArtifact skillArtifact(String body) {
        return new SkillArtifact("inspect-config", "inspect config safely", "inline",
                List.of("ReadFile"), body,
                Map.of("notes.md", "facts"), Map.of("verify.cmd", "echo verify"),
                List.of(new FactualStep("Observed read", List.of(1L))),
                List.of("atom-a"), List.of(1L, 2L));
    }

    private interface FailedActivationMarker { }
}
