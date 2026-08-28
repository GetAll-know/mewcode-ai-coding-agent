package com.codepilot.mcp;

import com.codepilot.evolution.canary.OutcomeSignalAggregator;
import com.codepilot.session.event.InMemorySessionEventLog;
import com.codepilot.session.event.SessionEventRecorder;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpOutcomeIntegrationTest {
    @Test
    void disconnectedMcpCallBecomesToolErrorAndCannotProduceSuccessfulOutcome() throws Exception {
        var tool = McpManager.toolForTest("docs", "lookup", request -> {
            throw new IllegalStateException("connection closed");
        });
        var result = tool.execute(Map.of("query", "value"));
        assertTrue(result.isError());

        var log = new InMemorySessionEventLog("mcp-disconnected");
        var recorder = new SessionEventRecorder(log);
        recorder.userMessage("look it up");
        recorder.toolCall("call", tool.name(), Map.of("query", "value"));
        recorder.toolResult("call", tool.name(), result.output(), result.isError(), 1);
        recorder.sessionEnded("completed");

        var signals = new OutcomeSignalAggregator().aggregate(log.events());
        assertEquals(1, signals.toolErrors());
        assertFalse(signals.completed());
        assertTrue(log.events().stream().anyMatch(event -> event.data().path("is_error").asBoolean()));
    }
}
