package com.codepilot.agent;

import com.codepilot.config.ProviderConfig;
import com.codepilot.compact.provider.CompactionProvider;
import com.codepilot.conversation.ConversationManager;
import com.codepilot.llm.LlmClient;
import com.codepilot.llm.StreamEvent;
import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.InMemorySessionEventLog;
import com.codepilot.session.event.SessionEventRecorder;
import com.codepilot.session.event.projection.ModelHistoryProjection;
import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolCategory;
import com.codepilot.tool.ToolRegistry;
import com.codepilot.tool.ToolResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentSessionEventIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    void modelVisibleMessagesToolsAndResultsAreDurablyRepresented() throws Exception {
        AtomicInteger request = new AtomicInteger();
        LlmClient client = (conversation, tools) -> request.getAndIncrement() == 0
                ? events(new StreamEvent.ToolCallStart("c1", "Probe"),
                         new StreamEvent.ToolCallComplete("c1", "Probe", Map.of("value", "x")),
                         new StreamEvent.StreamEnd("tool_use", 10, 2))
                : events(new StreamEvent.TextDelta("complete"),
                         new StreamEvent.StreamEnd("end_turn", 15, 3));
        ToolRegistry tools = new ToolRegistry();
        tools.register(probe());
        InMemorySessionEventLog log = new InMemorySessionEventLog("session");
        SessionEventRecorder recorder = new SessionEventRecorder(log);
        recorder.userMessage("run probe");
        Agent agent = new Agent(client, tools, "openai", config());
        agent.setWorkDir(tempDir.toString());
        agent.setSystemPrompt("system-v1");
        agent.setSessionRecorder(recorder);
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("run probe");

        List<AgentEvent> observed = drain(agent.run(conversation));

        assertTrue(observed.getLast() instanceof AgentEvent.LoopComplete);
        assertEquals(0, tools.activeChildLayerCount());
        assertEquals(2, log.events().stream()
                .filter(event -> EventTypes.REQUEST_CONTEXT.equals(event.type())).count());
        assertEquals(1, log.events().stream()
                .filter(event -> EventTypes.TOOL_CALL.equals(event.type())).count());
        assertEquals(1, log.events().stream()
                .filter(event -> EventTypes.TOOL_RESULT.equals(event.type())).count());
        assertTrue(log.events().stream().anyMatch(event -> EventTypes.TURN_ENDED.equals(event.type())));
        assertEquals("complete", ModelHistoryProjection.project(log.events())
                .getMessages().getLast().getContent());
        var latestRequest = log.events().stream()
                .filter(event -> EventTypes.REQUEST_CONTEXT.equals(event.type())).toList().getLast();
        assertEquals("Probe", latestRequest.data().path("tools").get(0).path("name").asText());
        var latestHeader = log.events().stream()
                .filter(event -> EventTypes.REQUEST_HEADER.equals(event.type())).toList().getLast();
        assertTrue(latestHeader.data().path("messages").isArray());
        assertEquals("Probe", latestHeader.data().path("tools").get(0).path("name").asText());
    }

    @Test
    void compactionFailureDoesNotForgeBoundaryEvents() throws Exception {
        LlmClient client = (conversation, tools) -> events(
                new StreamEvent.TextDelta("complete"),
                new StreamEvent.StreamEnd("end_turn", 4, 1));
        InMemorySessionEventLog log = new InMemorySessionEventLog("session");
        Agent agent = new Agent(client, new ToolRegistry(), "openai", config());
        agent.setWorkDir(tempDir.toString());
        agent.setSessionRecorder(new SessionEventRecorder(log));
        agent.setCompactionProvider(new CompactionProvider() {
            public Result manage(Request request) { throw new IllegalStateException("compact failed"); }
            public Result force(Request request) { throw new IllegalStateException("compact failed"); }
        });
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("hello");

        drain(agent.run(conversation));

        assertTrue(log.events().stream().noneMatch(event ->
                event.type().startsWith("compaction/")));
    }

    @Test
    void perTurnMemoryIsModelVisibleButInjectionEventContainsOnlyMetadata() throws Exception {
        var modelMessages = new AtomicReference<List<com.codepilot.conversation.Message>>();
        LlmClient client = (conversation, tools) -> {
            modelMessages.set(conversation.getMessages());
            return events(new StreamEvent.TextDelta("complete"),
                    new StreamEvent.StreamEnd("end_turn", 4, 1));
        };
        var log = new InMemorySessionEventLog("session-memory");
        var agent = new Agent(client, new ToolRegistry(), "openai", config());
        agent.setWorkDir(tempDir.toString());
        agent.setSessionId("session-memory");
        agent.setAgentId("agent-memory");
        agent.setSessionRecorder(new SessionEventRecorder(log, "profile-a", "agent-memory"));
        com.codepilot.runtime.spi.TurnContextContributor memory =
                new com.codepilot.runtime.spi.TurnContextContributor() {
                    public String id() { return "memory"; }
                    public int order() { return 200; }
                    public Contribution contribute(com.codepilot.runtime.plugin.ServiceScope scope,
                                                   Request request) {
                        assertEquals("question", request.userQuery());
                        assertTrue(request.visibleContentHashes().contains(sha256("question")));
                        assertTrue(request.visibleNormalizedKeys().contains("question"));
                        return new Contribution("<memory-context>safe claim</memory-context>",
                                java.util.Set.of("00000000-0000-0000-0000-000000000001"),
                                8, "retrieval-v1", "");
                    }
                };
        agent.setTurnContextRuntime(com.codepilot.runtime.plugin.ServiceScope.global("global"),
                "profile-a", "project-a", List.of(memory),
                (session, turn) -> new com.codepilot.memory.v2.api.WorkingMemorySnapshot(
                        "resume", List.of(), List.of(), List.of(), Map.of(), true));
        var conversation = new ConversationManager();
        conversation.addUserMessage("question");

        drain(agent.run(conversation));

        assertTrue(modelMessages.get().stream().anyMatch(message ->
                message.getContent() != null && message.getContent().contains("safe claim")));
        var injected = log.events().stream().filter(event ->
                EventTypes.CONTEXT_INJECTED.equals(event.type())).findFirst().orElseThrow();
        assertFalse(injected.data().has("content"));
        assertEquals("memory-v2", injected.data().path("source").asText());
        assertEquals(8, injected.data().path("token_count").asInt());
        assertEquals("complete", ModelHistoryProjection.project(log.events())
                .getMessages().getLast().getContent());
    }

    private static ProviderConfig config() {
        ProviderConfig config = new ProviderConfig();
        config.setProtocol("openai");
        config.setModel("test-model");
        config.setContextWindow(128_000);
        config.setMaxOutputTokens(1_024);
        return config;
    }

    private static Tool probe() {
        return new Tool() {
            public String name() { return "Probe"; }
            public String description() { return "probe"; }
            public ToolCategory category() { return ToolCategory.READ; }
            public Map<String, Object> schema() {
                return Map.of("name", name(), "description", description(),
                        "input_schema", Map.of("type", "object"));
            }
            public ToolResult execute(Map<String, Object> args) { return ToolResult.success("ok"); }
        };
    }

    private static BlockingQueue<StreamEvent> events(StreamEvent... events) {
        BlockingQueue<StreamEvent> queue = new LinkedBlockingQueue<>();
        queue.addAll(List.of(events));
        return queue;
    }

    private static String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static List<AgentEvent> drain(BlockingQueue<AgentEvent> queue) throws Exception {
        List<AgentEvent> result = new ArrayList<>();
        while (true) {
            AgentEvent event = queue.poll(5, TimeUnit.SECONDS);
            assertTrue(event != null, "agent did not complete");
            result.add(event);
            if (event instanceof AgentEvent.LoopComplete) return result;
        }
    }
}
