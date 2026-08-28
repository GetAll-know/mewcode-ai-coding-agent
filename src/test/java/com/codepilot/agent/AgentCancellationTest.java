package com.codepilot.agent;

import com.codepilot.config.ProviderConfig;
import com.codepilot.conversation.ConversationManager;
import com.codepilot.llm.LlmClient;
import com.codepilot.llm.StreamEvent;
import com.codepilot.tool.ToolRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class AgentCancellationTest {
    @Test
    void cancelInterruptsActiveStreamWaitAndCompletesLoopPromptly() throws Exception {
        BlockingQueue<StreamEvent> stalledStream = new LinkedBlockingQueue<>();
        LlmClient client = (conversation, tools) -> stalledStream;
        ProviderConfig config = new ProviderConfig();
        config.setProtocol("openai");
        config.setModel("test-model");
        config.setContextWindow(128_000);
        config.setMaxOutputTokens(1_024);
        Agent agent = new Agent(client, new ToolRegistry(), "openai", config);
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("wait");

        BlockingQueue<AgentEvent> events = agent.run(conversation);
        Thread.sleep(25);
        long started = System.nanoTime();
        agent.cancel();

        AgentEvent terminal = events.poll(1, TimeUnit.SECONDS);
        long elapsedMillis = Duration.ofNanos(System.nanoTime() - started).toMillis();
        assertInstanceOf(AgentEvent.LoopComplete.class, terminal);
        assertEquals(0, ((AgentEvent.LoopComplete) terminal).totalTurns());
        assertTrue(elapsedMillis < 500, "cancellation latency was " + elapsedMillis + " ms");
    }
}
