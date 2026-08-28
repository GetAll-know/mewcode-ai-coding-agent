package com.codepilot.runtime.plugin.builtin;

import com.codepilot.runtime.plugin.*;
import com.codepilot.runtime.spi.SessionFactory;
import com.codepilot.runtime.spi.SkillExecutionService;
import com.codepilot.session.event.EventTypes;
import com.codepilot.skill.SkillCatalog;
import com.codepilot.skill.SkillHost;
import com.codepilot.skill.provider.SkillDescriptor;
import com.codepilot.skill.provider.SkillProvider;
import com.codepilot.skill.provider.SkillVersionRef;
import com.codepilot.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class SkillExecutionPluginTest {
    @TempDir Path temp;

    @Test
    void pluginOwnsLookupExecutionAndOutcomeRecordingForReplaceableProvider() throws Exception {
        var skill = new SkillCatalog.Skill(new SkillCatalog.SkillMeta(
                "inspect", "inspect safely", "", List.of(), List.of(),
                "inline", "", "none"), "Inspect $ARGUMENTS", null, true);
        SkillProvider provider = new SkillProvider() {
            public List<SkillDescriptor> list() {
                return List.of(new SkillDescriptor("inspect", "inspect safely", "inline",
                        List.of(), "test-provider", new SkillVersionRef("a".repeat(64))));
            }
            public Optional<SkillCatalog.Skill> load(String name) {
                return "inspect".equals(name) ? Optional.of(skill) : Optional.empty();
            }
            public String source(String name) { return "test-provider"; }
            public Map<String, String> errors() { return Map.of(); }
            public void reload() { }
        };
        CodePilotPlugin catalog = new CodePilotPlugin() {
            public PluginDescriptor descriptor() { return PluginDescriptor.of("skill-catalog", "1.0.0"); }
            public CapabilityManifest capabilities() {
                return new CapabilityManifest(Set.of(new CapabilityOffer(
                        CapabilityKey.of(SkillProvider.class), "1.0.0", true)), Set.of());
            }
            public Registration mount(PluginContext context) {
                return context.registerSingleton(SkillProvider.class, provider);
            }
        };
        var services = new ServiceRegistry();
        var scope = ServiceScope.global("skill-execution-test");
        var manager = new PluginManager(services, new RuntimeEventBus(), scope);
        try {
            manager.mountAll(List.of(catalog, new SessionPlugin(temp.toString()),
                    new SkillExecutionPlugin()));
            var sessions = services.findSingleton(scope, SessionFactory.class).orElseThrow();
            var recorder = sessions.open("session-a", false);
            var service = services.findSingleton(scope, SkillExecutionService.class).orElseThrow();
            var host = new Host();

            assertEquals(List.of("inspect"), service.list().stream()
                    .map(SkillExecutionService.SkillView::name).toList());
            var result = service.execute("inspect", "src", "session-a", host, null);

            assertFalse(result.forked());
            assertEquals("Inspect src", result.output());
            assertEquals("Inspect src", host.body);
            assertTrue(recorder.log().events().stream()
                    .anyMatch(event -> EventTypes.SKILL_OUTCOME.equals(event.type())));
        } finally {
            manager.close();
        }
    }

    private static final class Host implements SkillHost {
        private final ToolRegistry tools = new ToolRegistry();
        private String body;
        public void activateSkill(String name, String value) { body = value; }
        public void setToolFilter(Predicate<String> filter) { }
        public ToolRegistry toolRegistry() { return tools; }
    }
}
