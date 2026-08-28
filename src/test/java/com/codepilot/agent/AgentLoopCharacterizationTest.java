package com.codepilot.agent;

import com.codepilot.config.ProviderConfig;
import com.codepilot.conversation.ConversationManager;
import com.codepilot.llm.LlmClient;
import com.codepilot.llm.StreamEvent;
import com.codepilot.permission.PermissionChecker;
import com.codepilot.permission.PermissionMode;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Locks down the pre-plugin Agent loop behavior used as the M0 migration baseline. */
class AgentLoopCharacterizationTest {

    @TempDir
    Path tempDir;

    @Test
    void ordinaryAnswerCompletesInOneIterationWithoutTurnComplete() throws Exception {
        LlmClient client = (conversation, tools) -> events(
                new StreamEvent.TextDelta("hello"),
                new StreamEvent.StreamEnd("end_turn", 7, 2));
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("question");

        List<AgentEvent> observed = run(agent(client, new ToolRegistry()), conversation);

        assertTrue(observed.stream().anyMatch(e -> e instanceof AgentEvent.StreamText text
                && text.text().equals("hello")));
        assertTrue(observed.stream().noneMatch(AgentEvent.TurnComplete.class::isInstance));
        assertTrue(observed.getLast() instanceof AgentEvent.LoopComplete complete
                && complete.totalTurns() == 1);
        assertEquals(List.of("user", "assistant"), conversation.getMessages().stream()
                .map(message -> message.getRole()).toList());
    }

    @Test
    void singleToolAddsResultThenRequestsASecondModelIteration() throws Exception {
        AtomicInteger streams = new AtomicInteger();
        LlmClient client = (conversation, tools) -> streams.getAndIncrement() == 0
                ? events(new StreamEvent.ToolCallStart("call-1", "Probe"),
                         new StreamEvent.ToolCallComplete("call-1", "Probe", Map.of()),
                         new StreamEvent.StreamEnd("tool_use", 8, 1))
                : events(new StreamEvent.TextDelta("done"),
                         new StreamEvent.StreamEnd("end_turn", 9, 2));
        AtomicInteger executions = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register(tool("Probe", ToolCategory.READ, executions));
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("use one tool");

        List<AgentEvent> observed = run(agent(client, registry), conversation);

        assertEquals(2, streams.get());
        assertEquals(1, executions.get());
        assertEquals(1, observed.stream().filter(AgentEvent.TurnComplete.class::isInstance).count());
        assertEquals(1, observed.stream().filter(AgentEvent.ToolResultEvent.class::isInstance).count());
        assertTrue(observed.getLast() instanceof AgentEvent.LoopComplete complete
                && complete.totalTurns() == 2);
    }

    @Test
    void multipleToolsProduceOneResultPerCallInInputOrder() throws Exception {
        AtomicInteger streams = new AtomicInteger();
        LlmClient client = (conversation, tools) -> streams.getAndIncrement() == 0
                ? events(new StreamEvent.ToolCallStart("call-a", "ProbeA"),
                         new StreamEvent.ToolCallComplete("call-a", "ProbeA", Map.of()),
                         new StreamEvent.ToolCallStart("call-b", "ProbeB"),
                         new StreamEvent.ToolCallComplete("call-b", "ProbeB", Map.of()),
                         new StreamEvent.StreamEnd("tool_use", 8, 1))
                : events(new StreamEvent.TextDelta("done"),
                         new StreamEvent.StreamEnd("end_turn", 9, 2));
        ToolRegistry registry = new ToolRegistry();
        registry.register(tool("ProbeA", ToolCategory.READ, new AtomicInteger()));
        registry.register(tool("ProbeB", ToolCategory.READ, new AtomicInteger()));
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("use two tools");

        List<AgentEvent> observed = run(agent(client, registry), conversation);
        List<String> resultIds = observed.stream()
                .filter(AgentEvent.ToolResultEvent.class::isInstance)
                .map(AgentEvent.ToolResultEvent.class::cast)
                .map(AgentEvent.ToolResultEvent::toolId)
                .toList();

        assertEquals(List.of("call-a", "call-b"), resultIds);
    }

    @Test
    void hardPermissionDenialBecomesToolErrorAndNeverInvokesToolBody() throws Exception {
        AtomicInteger streams = new AtomicInteger();
        LlmClient client = (conversation, tools) -> streams.getAndIncrement() == 0
                ? events(new StreamEvent.ToolCallStart("call-1", "Bash"),
                         new StreamEvent.ToolCallComplete(
                             "call-1", "Bash", Map.of("command", "rm -rf /")),
                         new StreamEvent.StreamEnd("tool_use", 8, 1))
                : events(new StreamEvent.TextDelta("denied"),
                         new StreamEvent.StreamEnd("end_turn", 9, 2));
        AtomicInteger executions = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register(tool("Bash", ToolCategory.COMMAND, executions));
        Agent agent = agent(client, registry);
        agent.setChecker(new PermissionChecker(PermissionMode.BYPASS, tempDir));
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("unsafe command");

        List<AgentEvent> observed = run(agent, conversation);
        AgentEvent.ToolResultEvent denied = observed.stream()
                .filter(AgentEvent.ToolResultEvent.class::isInstance)
                .map(AgentEvent.ToolResultEvent.class::cast)
                .findFirst().orElseThrow();

        assertEquals(0, executions.get());
        assertTrue(denied.isError());
        assertTrue(denied.output().contains("Dangerous command detected"));
    }

    private Agent agent(LlmClient client, ToolRegistry registry) {
        Agent agent = new Agent(client, registry, "openai", config());
        agent.setWorkDir(tempDir.toString());
        agent.setMaxIterations(5);
        return agent;
    }

    private static ProviderConfig config() {
        ProviderConfig config = new ProviderConfig();
        config.setProtocol("openai");
        config.setModel("test-model");
        config.setContextWindow(128_000);
        config.setMaxOutputTokens(1_024);
        return config;
    }

    private static BlockingQueue<StreamEvent> events(StreamEvent... values) {
        BlockingQueue<StreamEvent> queue = new LinkedBlockingQueue<>();
        queue.addAll(List.of(values));
        return queue;
    }

    private static List<AgentEvent> run(Agent agent, ConversationManager conversation) throws Exception {
        BlockingQueue<AgentEvent> queue = agent.run(conversation);
        List<AgentEvent> observed = new ArrayList<>();
        while (true) {
            AgentEvent event = queue.poll(5, TimeUnit.SECONDS);
            assertTrue(event != null, "agent did not finish within five seconds");
            observed.add(event);
            if (event instanceof AgentEvent.LoopComplete) return observed;
        }
    }

    private static Tool tool(String name, ToolCategory category, AtomicInteger executions) {
        return new Tool() {
            public String name() { return name; }
            public String description() { return "characterization tool"; }
            public ToolCategory category() { return category; }
            public Map<String, Object> schema() {
                return Map.of("name", name, "description", description(),
                        "input_schema", Map.of("type", "object"));
            }
            public ToolResult execute(Map<String, Object> args) {
                executions.incrementAndGet();
                return ToolResult.success("ok-" + name);
            }
        };
    }
}
