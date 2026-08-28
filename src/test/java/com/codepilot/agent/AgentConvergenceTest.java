package com.codepilot.agent;

import com.codepilot.config.ProviderConfig;
import com.codepilot.conversation.ConversationManager;
import com.codepilot.llm.LlmClient;
import com.codepilot.llm.StreamEvent;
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

class AgentConvergenceTest {

    @TempDir
    Path tempDir;

    @Test
    void repeatedToolLoopWarnsThenStopsBeforeMaxIterations() throws Exception {
        AtomicInteger streams = new AtomicInteger();
        LlmClient client = (conversation, tools) -> {
            int turn = streams.incrementAndGet();
            BlockingQueue<StreamEvent> events = new LinkedBlockingQueue<>();
            events.add(new StreamEvent.ToolCallStart("call-" + turn, "ReadProbe"));
            events.add(new StreamEvent.ToolCallComplete(
                    "call-" + turn, "ReadProbe", Map.of("path", "unchanged.txt")));
            events.add(new StreamEvent.StreamEnd("tool_use", 10, 2));
            return events;
        };

        AtomicInteger executions = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register(countingReadTool(executions));

        ProviderConfig config = new ProviderConfig();
        config.setProtocol("openai");
        config.setModel("test-model");
        config.setContextWindow(128_000);
        config.setMaxOutputTokens(1_024);

        Agent agent = new Agent(client, registry, "openai", config);
        agent.setMaxIterations(10);
        agent.setWorkDir(tempDir.toString());

        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("Read the same file forever");
        BlockingQueue<AgentEvent> queue = agent.run(conversation);

        List<AgentEvent> observed = new ArrayList<>();
        while (true) {
            AgentEvent event = queue.poll(5, TimeUnit.SECONDS);
            assertTrue(event != null, "Agent did not finish within the test timeout");
            observed.add(event);
            if (event instanceof AgentEvent.LoopComplete) break;
        }

        assertEquals(4, streams.get());
        assertEquals(2, executions.get());
        assertTrue(observed.stream().anyMatch(event -> event instanceof AgentEvent.RetryEvent));
        assertTrue(observed.stream().anyMatch(event -> event instanceof AgentEvent.ErrorEvent error
                && error.message().contains("convergence guard")));
        assertTrue(observed.get(observed.size() - 1) instanceof AgentEvent.LoopComplete complete
                && complete.totalTurns() == 4);
    }

    private static Tool countingReadTool(AtomicInteger executions) {
        return new Tool() {
            @Override
            public String name() {
                return "ReadProbe";
            }

            @Override
            public String description() {
                return "Counts executions for convergence testing";
            }

            @Override
            public ToolCategory category() {
                return ToolCategory.READ;
            }

            @Override
            public Map<String, Object> schema() {
                return Map.of(
                        "name", name(),
                        "description", description(),
                        "input_schema", Map.of("type", "object", "properties", Map.of())
                );
            }

            @Override
            public ToolResult execute(Map<String, Object> args) {
                executions.incrementAndGet();
                return ToolResult.success("unchanged");
            }
        };
    }
}
