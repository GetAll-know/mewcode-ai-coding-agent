package com.codepilot.agent;

import com.codepilot.agent.profile.AgentProfiles;
import com.codepilot.config.ProviderConfig;
import com.codepilot.llm.LlmClient;
import com.codepilot.llm.StreamEvent;
import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.InMemorySessionEventLog;
import com.codepilot.session.event.SessionEventRecorder;
import com.codepilot.skill.SkillCatalog;
import com.codepilot.skill.SkillExecutor;
import com.codepilot.skill.provider.SkillDescriptor;
import com.codepilot.skill.provider.SkillVersionRef;
import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolCategory;
import com.codepilot.tool.ToolRegistry;
import com.codepilot.tool.ToolResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AgentSkillIntegrationTest {
    @Test
    void inlineSkillRecordsVersionedEventAndRecoveryStateWithinProfileBoundary() {
        LlmClient unused = (conversation, tools) -> { throw new AssertionError(); };
        var registry = new ToolRegistry();
        registry.register(tool("ReadFile"));
        registry.register(tool("WriteFile"));
        var config = new ProviderConfig();
        config.setProtocol("openai");
        config.setModel("test");
        var agent = new Agent(unused, registry, "openai", config);
        agent.setProfile(AgentProfiles.SAFE);
        var log = new InMemorySessionEventLog("s");
        agent.setSessionRecorder(new SessionEventRecorder(log));
        var meta = new SkillCatalog.SkillMeta("inspect", "test", "", List.of(),
                List.of("ReadFile"), "inline", "", "none");
        var skill = new SkillCatalog.Skill(meta, "Inspect $ARGUMENTS", null, true);
        var descriptor = new SkillDescriptor("inspect", "test", "inline",
                List.of("ReadFile"), "project", new SkillVersionRef("a".repeat(64)));

        SkillExecutor.executeInline(skill, "src", agent, descriptor);

        var event = log.events().stream().filter(value -> EventTypes.SKILL_INVOKED.equals(value.type()))
                .findFirst().orElseThrow();
        assertEquals("a".repeat(64), event.data().path("version").asText());
        assertEquals("project", event.data().path("source").asText());
        assertEquals("Inspect src", agent.getRecoveryState().snapshotSkills().getFirst().body());

        var unsafeMeta = new SkillCatalog.SkillMeta("unsafe", "test", "", List.of(),
                List.of("WriteFile"), "inline", "", "none");
        assertThrows(IllegalStateException.class, () -> SkillExecutor.executeInline(
                new SkillCatalog.Skill(unsafeMeta, "write", null, true), "", agent));
    }

    @Test
    void skillAllowlistHidesSchemaAndBlocksDirectExecution() throws Exception {
        AtomicInteger writes = new AtomicInteger();
        AtomicInteger requests = new AtomicInteger();
        LlmClient client = (conversation, schemas) -> {
            if (requests.getAndIncrement() == 0) {
                assertEquals(List.of("ReadFile"), schemas.stream()
                        .map(schema -> schema.get("name").toString()).toList());
                return events(new StreamEvent.ToolCallStart("w", "WriteFile"),
                        new StreamEvent.ToolCallComplete("w", "WriteFile", Map.of()),
                        new StreamEvent.StreamEnd("tool_use", 1, 1));
            }
            return events(new StreamEvent.TextDelta("done"),
                    new StreamEvent.StreamEnd("end_turn", 1, 1));
        };
        var registry = new ToolRegistry();
        registry.register(tool("ReadFile"));
        registry.register(new Tool() {
            public String name() { return "WriteFile"; }
            public String description() { return "write"; }
            public ToolCategory category() { return ToolCategory.WRITE; }
            public Map<String, Object> schema() { return Map.of("name", name(), "input_schema", Map.of()); }
            public ToolResult execute(Map<String, Object> args) { writes.incrementAndGet(); return ToolResult.success("ok"); }
        });
        var config = new ProviderConfig();
        config.setProtocol("openai");
        config.setModel("test");
        config.setContextWindow(128_000);
        var agent = new Agent(client, registry, "openai", config);
        var skill = new SkillCatalog.Skill(new SkillCatalog.SkillMeta("read", "test", "",
                List.of(), List.of("ReadFile"), "inline", "", "none"), "read", null, true);
        SkillExecutor.executeInline(skill, "", agent);
        var conversation = new com.codepilot.conversation.ConversationManager();
        conversation.addUserMessage("run");

        var queue = agent.run(conversation);
        while (!(queue.poll(5, TimeUnit.SECONDS) instanceof AgentEvent.LoopComplete)) { }

        assertEquals(0, writes.get());
    }

    private static java.util.concurrent.BlockingQueue<StreamEvent> events(StreamEvent... values) {
        var queue = new LinkedBlockingQueue<StreamEvent>();
        queue.addAll(List.of(values));
        return queue;
    }

    private static Tool tool(String name) {
        return new Tool() {
            public String name() { return name; }
            public String description() { return "test"; }
            public ToolCategory category() { return ToolCategory.READ; }
            public Map<String, Object> schema() { return Map.of("name", name, "input_schema", Map.of()); }
            public ToolResult execute(Map<String, Object> args) { return ToolResult.success("ok"); }
        };
    }
}
