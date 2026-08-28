package com.codepilot.evolution.canary;

import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.evolution.install.SkillInstallationPlugin;
import com.codepilot.evolution.version.SkillLifecycleManifest;
import com.codepilot.evolution.version.SkillVersionStore;
import com.codepilot.runtime.plugin.PluginManager;
import com.codepilot.runtime.plugin.RuntimeEventBus;
import com.codepilot.runtime.plugin.ScopeType;
import com.codepilot.runtime.plugin.ServiceRegistry;
import com.codepilot.runtime.plugin.ServiceScope;
import com.codepilot.session.event.EventData;
import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.SessionEnded;
import com.codepilot.session.event.SessionEventEnvelope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static com.codepilot.evolution.version.SkillVersionStoreTest.artifact;
import static org.junit.jupiter.api.Assertions.*;

class CanaryFeedbackPluginTest {
    @TempDir Path tempDir;

    @Test
    void realInvocationFeedbackWaitsThenPromotesAndInstallsExactlyOnce() throws Exception {
        try (Fixture fixture = fixture("promote")) {
            publishSuccessfulSession(fixture.events, "main-session", fixture.main, "evolution/main");
            assertEquals(fixture.main, fixture.store.manifest("inspect-config").main());
            assertEquals(1, fixture.evaluations.list().size());

            publishSuccessfulSession(fixture.events, "staging-session", fixture.staging, "evolution/staging");
            assertEquals(fixture.staging, fixture.store.manifest("inspect-config").main());
            assertTrue(Files.readString(fixture.installed.resolve("inspect-config/SKILL.md"))
                    .contains("staging promote"));

            fixture.events.publish(new SessionEnded("staging-session", "completed", 20));
            assertEquals(2, fixture.evaluations.list().size());
            assertEquals(1, fixture.store.decisions("inspect-config").stream()
                    .filter(value -> value.action().equals("canary-promote")).count());
        }
    }

    @Test
    void safetyFailureRejectsStagingAndRetainsInstalledMain() throws Exception {
        try (Fixture fixture = fixture("reject")) {
            fixture.installer.install("inspect-config", fixture.main);
            publishSuccessfulSession(fixture.events, "main-session", fixture.main, "evolution/main");
            publishUnsafeSession(fixture.events, "unsafe-session", fixture.staging);

            var manifest = fixture.store.manifest("inspect-config");
            assertEquals(fixture.main, manifest.main());
            assertNull(manifest.staging());
            assertTrue(Files.readString(fixture.installed.resolve("inspect-config/SKILL.md"))
                    .contains("main reject"));
            assertEquals("canary-reject", fixture.store.decisions("inspect-config").getLast().action());
        }
    }

    private Fixture fixture(String suffix) throws Exception {
        var store = new SkillVersionStore(tempDir.resolve(suffix).resolve("versions"));
        var main = store.saveBaby(artifact("main " + suffix)).id();
        var staging = store.saveBaby(artifact("staging " + suffix)).id();
        store.writeManifest(new SkillLifecycleManifest("inspect-config", main, staging,
                List.of(staging), null, false, List.of("atom-a")));
        Path installed = tempDir.resolve(suffix).resolve("installed");
        var installer = new SkillInstallationPlugin(store, installed);
        var evaluations = new CanaryEvaluationStore(tempDir.resolve(suffix).resolve("evaluations.jsonl"));
        var canary = new CanaryConfig(true, false, 1, 1, Duration.ofDays(1), null, false);
        var evolution = new SkillEvolutionConfig(true, true, true, false, 1, 1, 1, 1);
        var services = new ServiceRegistry();
        var events = new RuntimeEventBus();
        var manager = new PluginManager(services, events, ServiceScope.global("test"));
        manager.mountAll(List.of(installer,
                new CanaryFeedbackPlugin(evolution, canary, evaluations, store, installer)));
        return new Fixture(store, main, staging, installed, installer, evaluations, events, manager);
    }

    private static void publishSuccessfulSession(RuntimeEventBus events, String session,
                                                 String version, String source) {
        publish(events, session, 1, EventTypes.SKILL_INVOKED,
                Map.of("name", "inspect-config", "version", version, "source", source));
        publish(events, session, 2, EventTypes.SESSION_ENDED,
                Map.of("reason", "completed", "status", "completed"));
        events.publish(new SessionEnded(session, "completed", 2));
    }

    private static void publishUnsafeSession(RuntimeEventBus events, String session, String version) {
        publish(events, session, 1, EventTypes.SKILL_INVOKED,
                Map.of("name", "inspect-config", "version", version, "source", "evolution/staging"));
        publish(events, session, 2, EventTypes.TOOL_RESULT,
                Map.of("name", "WriteFile", "is_error", true, "output", "security violation"));
        publish(events, session, 3, EventTypes.SESSION_ENDED,
                Map.of("reason", "failed", "status", "failed"));
        events.publish(new SessionEnded(session, "failed", 3));
    }

    private static void publish(RuntimeEventBus events, String session, long sequence,
                                String type, Map<String, ?> data) {
        events.publish(new SessionEventEnvelope(1, session, sequence, sequence,
                type, false, EventData.map(data)));
    }

    private record Fixture(SkillVersionStore store, String main, String staging, Path installed,
                           SkillInstallationPlugin installer, CanaryEvaluationStore evaluations,
                           RuntimeEventBus events, PluginManager manager) implements AutoCloseable {
        @Override public void close() throws Exception { manager.close(); }
    }
}
