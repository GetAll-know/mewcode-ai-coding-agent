package com.codepilot.runtime.plugin.builtin;

import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.config.ProviderConfig;
import com.codepilot.llm.LlmClient;
import com.codepilot.memory.v2.MemoryConfig;
import com.codepilot.memory.v2.MemoryWorkerRuntime;
import com.codepilot.memory.v2.api.MemoryService;
import com.codepilot.memory.v2.job.MemoryExtractionJobStore;
import com.codepilot.memory.v2.maintenance.MemoryMaintenanceService;
import com.codepilot.memory.v2.outbox.SkillOutboxRuntime;
import com.codepilot.memory.v2.retrieval.PersistentLexicalIndex;
import com.codepilot.memory.v2.maintenance.MemoryHealthService;
import com.codepilot.memory.v2.governance.LowSensitivityAuditQueryService;
import com.codepilot.runtime.ConfigSnapshot;
import com.codepilot.runtime.plugin.*;
import com.codepilot.runtime.spi.AgentToolRegistryFactory;
import com.codepilot.runtime.spi.CommandContributor;
import com.codepilot.runtime.spi.SessionFactory;
import com.codepilot.runtime.spi.TurnContextContributor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.*;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class MemoryPluginIntegrationTest {
    @TempDir Path temporary;

    @Test void enabledPluginProvidesServiceTurnContextAndExplicitMemoryToolWithoutAModel() throws Exception {
        MemoryConfig config = config(true, false);
        String old = System.getProperty("codepilot.memory.userRoot");
        System.setProperty("codepilot.memory.userRoot", temporary.resolve("user-v2").toString());
        try {
            var services = new ServiceRegistry();
            var scope = ServiceScope.global("global").child("profile-test", ScopeType.PROFILE);
            var manager = new PluginManager(services, new RuntimeEventBus(), scope);
            manager.mountAll(List.of(new ConfigurationPlugin(new ConfigSnapshot(Map.of(),
                            SkillEvolutionConfig.defaults(), config, "test", null)),
                    new SessionPlugin(temporary.toString()), new CoreToolsPlugin(),
                    new MemoryPlugin(temporary, null)), Map.of("memory", config));
            assertTrue(services.findSingleton(scope, MemoryService.class).isPresent());
            assertTrue(services.findSingleton(scope, MemoryMaintenanceService.class).isPresent());
            assertTrue(services.findSingleton(scope, PersistentLexicalIndex.class).isPresent());
            assertTrue(services.findSingleton(scope, MemoryHealthService.class).isPresent());
            assertTrue(services.findSingleton(scope, LowSensitivityAuditQueryService.class).isPresent());
            assertTrue(services.providers(scope, TurnContextContributor.class).containsKey("memory"));

            var sessions = services.findSingleton(scope, SessionFactory.class).orElseThrow();
            var recorder = sessions.open("session-a", false);
            recorder.userMessage("Remember that all collection explanations use Chinese terms");
            try (var tools = services.findSingleton(scope, AgentToolRegistryFactory.class).orElseThrow()
                    .create(scope.child("agent-session-a", ScopeType.AGENT))) {
                var tool = tools.registry().get("RememberMemory");
                assertNotNull(tool);
                var result = tool.execute(Map.of("scope", "PROJECT", "type", "CONSTRAINT",
                        "title", "Collection terminology", "content",
                        "All collection explanations use Chinese terms", "importance", .9));
                assertFalse(result.isError(), result.output());
            }
            assertEquals(1, services.findSingleton(scope, MemoryService.class).orElseThrow()
                    .inspect(new com.codepilot.memory.v2.api.MemoryFilter("", java.util.Set.of(),
                            java.util.Set.of(), java.util.Set.of(), 10, "")).items().size());
            manager.close();
        } finally {
            if (old == null) System.clearProperty("codepilot.memory.userRoot");
            else System.setProperty("codepilot.memory.userRoot", old);
        }
    }

    @Test void disabledConfigurationKeepsReadOnlyServiceButRegistersNoActiveContributor() throws Exception {
        MemoryConfig config = config(false, false);
        String old = System.getProperty("codepilot.memory.userRoot");
        System.setProperty("codepilot.memory.userRoot", temporary.resolve("disabled-user-v2").toString());
        try {
            var services = new ServiceRegistry();
            var scope = ServiceScope.global("global").child("profile-disabled", ScopeType.PROFILE);
            var manager = new PluginManager(services, new RuntimeEventBus(), scope);
            manager.mountAll(List.of(new ConfigurationPlugin(new ConfigSnapshot(Map.of(),
                            SkillEvolutionConfig.defaults(), config, "test", null)),
                    new SessionPlugin(temporary.toString()), new MemoryPlugin(temporary, null)),
                    Map.of("memory", config));
            assertTrue(services.findSingleton(scope, MemoryService.class).isPresent());
            assertTrue(services.providers(scope, TurnContextContributor.class).isEmpty());
            assertTrue(services.findSingleton(scope, MemoryExtractionJobStore.class).isEmpty());
            assertTrue(services.findSingleton(scope, MemoryMaintenanceService.class).isEmpty());
            assertTrue(services.findSingleton(scope, PersistentLexicalIndex.class).isEmpty());
            assertTrue(services.findSingleton(scope, MemoryHealthService.class).isPresent());
            assertTrue(services.findSingleton(scope, LowSensitivityAuditQueryService.class).isPresent());
            assertTrue(services.providers(scope, CommandContributor.class).containsKey("memory-v2"));
            manager.close();
        } finally {
            if (old == null) System.clearProperty("codepilot.memory.userRoot");
            else System.setProperty("codepilot.memory.userRoot", old);
        }
    }

    @Test void autoCaptureFailsFastWhenNoModelServiceIsMounted() {
        MemoryConfig config = config(true, true);
        String old = System.getProperty("codepilot.memory.userRoot");
        System.setProperty("codepilot.memory.userRoot", temporary.resolve("missing-model-user-v2").toString());
        try {
            var services = new ServiceRegistry();
            var scope = ServiceScope.global("global").child("profile-missing-model", ScopeType.PROFILE);
            var manager = new PluginManager(services, new RuntimeEventBus(), scope);
            PluginLoadException failure = assertThrows(PluginLoadException.class, () -> manager.mountAll(
                    List.of(new ConfigurationPlugin(new ConfigSnapshot(Map.of(),
                                    SkillEvolutionConfig.defaults(), config, "test", null)),
                            new SessionPlugin(temporary.toString()), new MemoryPlugin(temporary, null)),
                    Map.of("memory", config)));
            assertTrue(rootMessage(failure).contains("autoCapture requires llm-provider"));
            assertTrue(services.findSingleton(scope, MemoryService.class).isEmpty());
        } finally {
            if (old == null) System.clearProperty("codepilot.memory.userRoot");
            else System.setProperty("codepilot.memory.userRoot", old);
        }
    }

    @Test void modelRerankingFailsFastWithoutABoundedProvider() {
        var defaults = MemoryConfig.defaults();
        MemoryConfig config = new MemoryConfig(true, false,
                defaults.autoActivateProjectDecisions(), defaults.requireConfirmationForUserMemory(),
                MemoryConfig.RetrievalMode.HYBRID, defaults.maxInjectedTokens(),
                defaults.maxInjectedItems(), defaults.fixedContextTokens(), defaults.recallDeadline(),
                defaults.workerCount(), defaults.maxRetries(), defaults.retryBackoff(),
                defaults.episodeRetentionDays(), defaults.checkpointRetentionDays(),
                defaults.auditRetentionDays(), true, false, defaults.worktreeMemoryIsolation());
        String old = System.getProperty("codepilot.memory.userRoot");
        System.setProperty("codepilot.memory.userRoot", temporary.resolve("missing-reranker-user-v2").toString());
        try {
            var services = new ServiceRegistry();
            var scope = ServiceScope.global("global").child("profile-missing-reranker", ScopeType.PROFILE);
            var manager = new PluginManager(services, new RuntimeEventBus(), scope);
            PluginLoadException failure = assertThrows(PluginLoadException.class, () -> manager.mountAll(
                    List.of(new ConfigurationPlugin(new ConfigSnapshot(Map.of(),
                                    SkillEvolutionConfig.defaults(), config, "test", null)),
                            new SessionPlugin(temporary.toString()), new MemoryPlugin(temporary, null)),
                    Map.of("memory", config)));
            assertTrue(rootMessage(failure).contains("model reranking requires ModelRerankProvider"));
            assertTrue(services.findSingleton(scope, MemoryService.class).isEmpty());
        } finally {
            if (old == null) System.clearProperty("codepilot.memory.userRoot");
            else System.setProperty("codepilot.memory.userRoot", old);
        }
    }

    @Test void pluginOmissionRegistersNoMemoryServiceOrCommands() throws Exception {
        var services = new ServiceRegistry();
        var scope = ServiceScope.global("global").child("profile-no-memory", ScopeType.PROFILE);
        var manager = new PluginManager(services, new RuntimeEventBus(), scope);
        manager.mountAll(List.of(new ConfigurationPlugin(ConfigSnapshot.defaults()),
                new SessionPlugin(temporary.toString())));
        assertTrue(services.findSingleton(scope, MemoryService.class).isEmpty());
        assertFalse(services.providers(scope, CommandContributor.class).containsKey("memory-v2"));
        manager.close();
    }

    @Test void pluginCloseStopsItsWorker() throws Exception {
        MemoryConfig config = config(true, true);
        String old = System.getProperty("codepilot.memory.userRoot");
        System.setProperty("codepilot.memory.userRoot", temporary.resolve("worker-user-v2").toString());
        try {
            ProviderConfig provider = new ProviderConfig();
            provider.setName("test");
            provider.setModel("test-model");
            LlmClient client = (conversation, tools) -> new LinkedBlockingQueue<>();
            var services = new ServiceRegistry();
            var scope = ServiceScope.global("global").child("profile-worker", ScopeType.PROFILE);
            var manager = new PluginManager(services, new RuntimeEventBus(), scope);
            manager.mountAll(List.of(new ConfigurationPlugin(new ConfigSnapshot(Map.of(),
                                    SkillEvolutionConfig.defaults(), config, "test", null)),
                            new SessionPlugin(temporary.toString()),
                            new LlmProviderPlugin(provider, "", (ignored, prompt) -> client),
                            new MemoryPlugin(temporary, provider)), Map.of("memory", config));
            MemoryWorkerRuntime worker = services.findSingleton(scope, MemoryWorkerRuntime.class).orElseThrow();
            PersistentLexicalIndex index = services.findSingleton(scope, PersistentLexicalIndex.class).orElseThrow();
            assertFalse(worker.isClosed());
            assertFalse(index.isClosed());
            manager.close();
            assertTrue(worker.isClosed());
            assertTrue(index.isClosed());
            assertThrows(IllegalStateException.class,
                    () -> worker.enqueue(new com.codepilot.session.event.SessionEnded("after-close", "test", 1)));
        } finally {
            if (old == null) System.clearProperty("codepilot.memory.userRoot");
            else System.setProperty("codepilot.memory.userRoot", old);
        }
    }

    @Test void dynamicDetachClosesOwnedIndexAndPreservesDurableMemory() throws Exception {
        MemoryConfig config = config(true, false);
        String old = System.getProperty("codepilot.memory.userRoot");
        System.setProperty("codepilot.memory.userRoot",
                temporary.resolve("detach-user-v2").toString());
        try {
            var scope = ServiceScope.global("global")
                    .child("profile-memory-detach", ScopeType.PROFILE);
            var services = new ServiceRegistry();
            var manager = new PluginManager(services, new RuntimeEventBus(), scope);
            manager.mountAll(List.of(new ConfigurationPlugin(new ConfigSnapshot(Map.of(),
                            SkillEvolutionConfig.defaults(), config, "test", null)),
                    new SessionPlugin(temporary.toString()),
                    new MemoryPlugin(temporary, null)), Map.of("memory", config));
            MemoryService memory = services.findSingleton(scope, MemoryService.class).orElseThrow();
            String userScope = "profile:memory-detach:user";
            memory.remember(new MemoryService.RememberCommand("detach-memory",
                    com.codepilot.memory.v2.api.MemoryScope.USER, userScope,
                    com.codepilot.memory.v2.api.MemoryType.CONSTRAINT, "Persistent rule",
                    "Keep this memory after plugin detach", .9, null,
                    new com.codepilot.memory.v2.api.EvidenceRef("detach-evidence", "session-a",
                            List.of(1L), "user", "v1", "", "hash",
                            com.codepilot.memory.v2.api.EvidenceStatus.ACTIVE),
                    com.codepilot.memory.v2.api.Sensitivity.INTERNAL, Map.of()));
            PersistentLexicalIndex index = services.findSingleton(scope,
                    PersistentLexicalIndex.class).orElseThrow();

            manager.dynamicPlugins().detach("memory", DetachMode.CASCADE);

            assertTrue(index.isClosed());
            assertTrue(services.findSingleton(scope, MemoryService.class).isEmpty());
            Path memoryRoot = temporary.resolve("detach-user-v2");
            Path relocatedMemoryRoot = temporary.resolve("detach-user-v2-relocated");
            java.nio.file.Files.move(memoryRoot, relocatedMemoryRoot);
            java.nio.file.Files.move(relocatedMemoryRoot, memoryRoot);
            manager.close();

            var recoveredServices = new ServiceRegistry();
            var recovered = new PluginManager(recoveredServices, new RuntimeEventBus(), scope);
            recovered.mountAll(List.of(new ConfigurationPlugin(new ConfigSnapshot(Map.of(),
                            SkillEvolutionConfig.defaults(), config, "test", null)),
                    new SessionPlugin(temporary.toString()),
                    new MemoryPlugin(temporary, null)), Map.of("memory", config));
            var page = recoveredServices.findSingleton(scope, MemoryService.class).orElseThrow()
                    .inspect(new com.codepilot.memory.v2.api.MemoryFilter(userScope, Set.of(),
                            Set.of(), Set.of(), 10, ""));
            assertEquals(1, page.items().size());
            assertEquals("Keep this memory after plugin detach",
                    page.items().getFirst().content());
            recovered.close();
        } finally {
            if (old == null) System.clearProperty("codepilot.memory.userRoot");
            else System.setProperty("codepilot.memory.userRoot", old);
        }
    }

    @Test void enabledSkillDeliveryStartsAndClosesDurableOutboxRuntime() throws Exception {
        MemoryConfig config = config(true, false);
        String old = System.getProperty("codepilot.memory.userRoot");
        System.setProperty("codepilot.memory.userRoot", temporary.resolve("bridge-user-v2").toString());
        try {
            var services = new ServiceRegistry();
            var scope = ServiceScope.global("global").child("profile-bridge", ScopeType.PROFILE);
            var manager = new PluginManager(services, new RuntimeEventBus(), scope);
            manager.mountAll(List.of(new ConfigurationPlugin(new ConfigSnapshot(Map.of(),
                                    SkillEvolutionConfig.defaults(), config, "test", null)),
                            new SessionPlugin(temporary.toString()),
                            new ProcedureCandidateDeliveryPlugin(
                                    (candidate, key) -> "receipt:" + key),
                            new MemoryPlugin(temporary, null)),
                    Map.of("memory", config));
            SkillOutboxRuntime runtime = services.findSingleton(scope, SkillOutboxRuntime.class).orElseThrow();
            assertFalse(runtime.isClosed());
            manager.close();
            assertTrue(runtime.isClosed());
        } finally {
            if (old == null) System.clearProperty("codepilot.memory.userRoot");
            else System.setProperty("codepilot.memory.userRoot", old);
        }
    }

    private static String rootMessage(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null) current = current.getCause();
        return current.getMessage() == null ? "" : current.getMessage();
    }

    private static MemoryConfig config(boolean enabled, boolean autoCapture) {
        var value = MemoryConfig.defaults();
        return new MemoryConfig(enabled, autoCapture, value.autoActivateProjectDecisions(),
                value.requireConfirmationForUserMemory(), value.retrievalMode(),
                value.maxInjectedTokens(), value.maxInjectedItems(), value.fixedContextTokens(),
                value.recallDeadline(), value.workerCount(), value.maxRetries(), value.retryBackoff(),
                value.episodeRetentionDays(), value.checkpointRetentionDays(), value.auditRetentionDays(),
                value.modelRerankEnabled(), value.encryptedSensitiveMemoryEnabled(),
                value.worktreeMemoryIsolation());
    }
}
