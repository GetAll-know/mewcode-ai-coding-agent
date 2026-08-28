package com.codepilot.telemetry;

import com.codepilot.runtime.plugin.*;
import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.InMemorySessionEventLog;
import com.codepilot.session.event.SessionEventRecorder;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TelemetryPluginTest {
    @Test
    void metricsAreProjectedOnlyFromEventsAndDiagnosticsRedactSecrets() throws Exception {
        var bus = new RuntimeEventBus();
        var services = new ServiceRegistry();
        var scope = ServiceScope.global("test");
        try (var manager = new PluginManager(services, bus, scope)) {
            manager.mountAll(java.util.List.of(new TelemetryPlugin(), new NoopPlugin()));
            var collector = services.findSingleton(scope, TelemetryCollector.class).orElseThrow();
            var log = new InMemorySessionEventLog("session-token=secret-value");
            var recorder = new SessionEventRecorder(log);
            recorder.turnEnded("turn-1", "completed");
            recorder.stepEnded("turn-1", 2, "completed");
            recorder.toolResult("call-1", "ReadFile", "ok", false, 7);
            recorder.usage(10, 4, 0, 0);
            log.events().forEach(bus::publish);
            bus.publish(new EvolutionRuntimeEvent(1, "s", "atomize", "completed", "token=hidden-value"));
            bus.publish(new EvolutionRuntimeEvent(2, "s", "queue", "depth", "7"));
            bus.publish(new EvolutionRuntimeEvent(3, "s", "job", "duration_ms", "12"));
            bus.publish(new EvolutionRuntimeEvent(4, "profile-a", "agent-a", "session-a",
                    "job-a", "version-a", "job", "succeeded", "ok"));
            bus.publish(new CanaryRuntimeEvent(1, "demo", "v1", "decision", "promote"));
            bus.publish(new PluginLifecycleEvent(5, "correlated", PluginState.ACTIVE, "",
                    "profile-a", "agent-a", "session-a"));
            var snapshot = collector.snapshot();
            assertEquals(1, snapshot.metrics().get("turn.ended"));
            assertEquals(1, snapshot.metrics().get("step.ended"));
            assertEquals(1, snapshot.metrics().get("tool.success"));
            assertEquals(10, snapshot.metrics().get("llm.input_tokens"));
            assertEquals(1, snapshot.metrics().get("evolution.atomize.completed"));
            assertEquals(7, snapshot.metrics().get("evolution.queue.depth"));
            assertEquals(12, snapshot.metrics().get("evolution.job.duration_ms"));
            assertEquals("profile-a", snapshot.diagnostics().get("evolution_profile"));
            assertEquals("agent-a", snapshot.diagnostics().get("evolution_agent"));
            assertEquals("session-a", snapshot.diagnostics().get("evolution_session"));
            assertEquals("job-a", snapshot.diagnostics().get("evolution_job"));
            assertEquals("version-a", snapshot.diagnostics().get("evolution_version"));
            assertEquals("profile-a", snapshot.diagnostics().get("plugin_profile"));
            assertEquals("agent-a", snapshot.diagnostics().get("plugin_agent"));
            assertEquals("session-a", snapshot.diagnostics().get("plugin_session"));
            assertEquals(1, snapshot.metrics().get("canary.decision.promote"));
            assertFalse(snapshot.diagnostics().toString().contains("hidden-value"));
            assertTrue(snapshot.metrics().keySet().stream().anyMatch(k -> k.startsWith("plugin.active")));
        }
    }

    private static final class NoopPlugin implements CodePilotPlugin {
        public PluginDescriptor descriptor() { return PluginDescriptor.of("after-telemetry", "1"); }
        public Registration mount(PluginContext context) { return Registration.noop(); }
    }
}
