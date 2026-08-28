package com.codepilot.agent;

import com.codepilot.agent.profile.AgentProfiles;
import com.codepilot.config.ProviderConfig;
import com.codepilot.conversation.ConversationManager;
import com.codepilot.llm.LlmClient;
import com.codepilot.llm.StreamEvent;
import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolCategory;
import com.codepilot.tool.ToolRegistry;
import com.codepilot.tool.ToolResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AgentProfileScopeIntegrationTest {
    @Test
    void reviewProfileHidesAndBlocksDirectWriteThenReleasesScope() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        AtomicInteger writes = new AtomicInteger();
        LlmClient client = (conversation, schemas) -> {
            if (requests.getAndIncrement() == 0) {
                assertTrue(schemas.stream().noneMatch(schema -> "WriteFile".equals(schema.get("name"))));
                return events(new StreamEvent.ToolCallStart("w", "WriteFile"),
                        new StreamEvent.ToolCallComplete("w", "WriteFile", Map.of()),
                        new StreamEvent.StreamEnd("tool_use", 2, 1));
            }
            return events(new StreamEvent.TextDelta("done"),
                    new StreamEvent.StreamEnd("end_turn", 3, 1));
        };
        var registry = new ToolRegistry();
        registry.register(tool("WriteFile", writes));
        var config = new ProviderConfig();
        config.setProtocol("openai");
        config.setModel("test");
        config.setContextWindow(128_000);
        var agent = new Agent(client, registry, "openai", config);
        agent.setProfile(AgentProfiles.REVIEW);
        var conversation = new ConversationManager();
        conversation.addUserMessage("write despite schema");

        List<AgentEvent> observed = drain(agent.run(conversation));

        assertEquals(0, writes.get());
        assertTrue(observed.stream().filter(AgentEvent.ToolResultEvent.class::isInstance)
                .map(AgentEvent.ToolResultEvent.class::cast).allMatch(AgentEvent.ToolResultEvent::isError));
        assertEquals(0, registry.activeChildLayerCount());
    }

    @Test
    void closeCancelsBlockedLoopAndReleasesAllToolScopes() throws Exception {
        LlmClient blocked = (conversation, schemas) -> new LinkedBlockingQueue<>();
        var registry = new ToolRegistry();
        var config = new ProviderConfig(); config.setProtocol("openai"); config.setModel("test");
        var agent = new Agent(blocked, registry, "openai", config);
        var conversation = new ConversationManager(); conversation.addUserMessage("wait");
        agent.run(conversation);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (registry.activeChildLayerCount() == 0 && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue(registry.activeChildLayerCount() > 0);

        agent.close();

        assertEquals(0, registry.activeChildLayerCount());
    }

    @Test
    void concurrentAgentsDoNotShareMutableProfileToolVisibility() throws Exception {
        var registry = new ToolRegistry(); registry.register(tool("WriteFile", new AtomicInteger()));
        var reviewSawWrite = new java.util.concurrent.atomic.AtomicBoolean();
        var codingSawWrite = new java.util.concurrent.atomic.AtomicBoolean();
        var codingSchemas = new java.util.concurrent.atomic.AtomicReference<List<Map<String,Object>>>(List.of());
        var codingRequests = new AtomicInteger();
        LlmClient reviewClient = (conversation, schemas) -> {
            reviewSawWrite.set(schemas.stream().anyMatch(schema -> "WriteFile".equals(schema.get("name"))));
            return events(new StreamEvent.TextDelta("review"), new StreamEvent.StreamEnd("end_turn", 1, 1));
        };
        LlmClient codingClient = (conversation, schemas) -> {
            codingRequests.incrementAndGet();
            codingSchemas.set(List.copyOf(schemas));
            codingSawWrite.set(schemas.stream().anyMatch(schema -> "WriteFile".equals(schema.get("name"))));
            return events(new StreamEvent.TextDelta("coding"), new StreamEvent.StreamEnd("end_turn", 1, 1));
        };
        var config = new ProviderConfig(); config.setProtocol("openai"); config.setModel("test");
        var review = new Agent(reviewClient, registry, "openai", config); review.setProfile(AgentProfiles.REVIEW);
        var coding = new Agent(codingClient, registry, "openai", config); coding.setProfile(AgentProfiles.CODING);
        var reviewConversation = new ConversationManager(); reviewConversation.addUserMessage("inspect");
        var codingConversation = new ConversationManager(); codingConversation.addUserMessage("edit");

        var codingQueue = coding.run(codingConversation);
        var reviewQueue = review.run(reviewConversation);
        var reviewEvents = drain(reviewQueue); var codingEvents = drain(codingQueue);

        assertFalse(reviewSawWrite.get());
        assertTrue(codingSawWrite.get(), "termination=" + coding.lastTerminationReason()
                + " requests=" + codingRequests.get() + " schemas=" + codingSchemas.get() + " events=" + codingEvents
                + " reviewEvents=" + reviewEvents);
        assertEquals(0, registry.activeChildLayerCount());
    }

    private static Tool tool(String name, AtomicInteger calls) {
        return new Tool() {
            public String name() { return name; }
            public String description() { return "test"; }
            public ToolCategory category() { return ToolCategory.WRITE; }
            public Map<String, Object> schema() { return Map.of("name", name, "input_schema", Map.of()); }
            public ToolResult execute(Map<String, Object> args) { calls.incrementAndGet(); return ToolResult.success("ok"); }
        };
    }

    private static BlockingQueue<StreamEvent> events(StreamEvent... values) {
        var queue = new LinkedBlockingQueue<StreamEvent>();
        queue.addAll(List.of(values));
        return queue;
    }

    private static List<AgentEvent> drain(BlockingQueue<AgentEvent> queue) throws Exception {
        var result = new ArrayList<AgentEvent>();
        while (true) {
            AgentEvent event = queue.poll(5, TimeUnit.SECONDS);
            assertNotNull(event);
            result.add(event);
            if (event instanceof AgentEvent.LoopComplete) return result;
        }
    }
}
