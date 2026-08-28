package com.codepilot.session.event;

import com.codepilot.conversation.ConversationManager;
import com.codepilot.conversation.ToolResultBlock;
import com.codepilot.conversation.ToolUseBlock;
import com.codepilot.session.event.projection.ModelHistoryProjection;
import com.codepilot.session.event.projection.ProjectionException;
import com.codepilot.session.event.projection.RecoveryProjection;
import com.codepilot.session.event.projection.RequestHeaderProjection;
import com.codepilot.session.event.projection.TelemetryProjection;
import com.codepilot.session.event.projection.TranscriptProjection;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionProjectionTest {

    @Test
    void multiStepToolRoundTripPreservesMessagesOrderAndCallIds() throws Exception {
        InMemorySessionEventLog log = new InMemorySessionEventLog("s");
        SessionEventRecorder recorder = new SessionEventRecorder(log);
        ConversationManager requestOne = new ConversationManager();
        requestOne.addUserMessage("inspect");
        recorder.userMessage("inspect");
        recorder.requestHeader("r1", "model", "openai", "system",
                requestOne, List.of(toolSchema("Read")));
        recorder.requestContext("r1", requestOne, List.of(toolSchema("Read")));
        recorder.assistantMessage("", List.of());
        recorder.toolCall("call-1", "Read", Map.of("path", "a.txt"));
        recorder.toolResult("call-1", "Read", "content", false, 12);

        ConversationManager requestTwo = new ConversationManager();
        requestTwo.addUserMessage("inspect");
        requestTwo.addAssistantFull("", List.of(),
                List.of(new ToolUseBlock("call-1", "Read", Map.of("path", "a.txt"))));
        requestTwo.addToolResultsMessage(List.of(new ToolResultBlock("call-1", "content", false)));
        recorder.requestContext("r2", requestTwo, List.of(toolSchema("Read")));
        recorder.assistantMessage("finished", List.of());

        ConversationManager rebuilt = ModelHistoryProjection.project(log.events());

        assertEquals(4, rebuilt.size());
        assertEquals("call-1", rebuilt.getMessages().get(1).getToolUses().getFirst().toolUseId());
        assertEquals("call-1", rebuilt.getMessages().get(2).getToolResults().getFirst().toolUseId());
        assertEquals("finished", rebuilt.getMessages().getLast().getContent());
        var header = RequestHeaderProjection.latest(log.events()).orElseThrow();
        assertEquals("model", header.model());
        assertEquals(1, header.messages().size());
        assertEquals(List.of("user", "tool_call", "tool_result", "assistant"),
                TranscriptProjection.project(log.events()).stream().map(TranscriptProjection.Entry::role).toList());
    }

    @Test
    void incompleteOrUnknownToolPairFailsLoudly() throws Exception {
        InMemorySessionEventLog log = new InMemorySessionEventLog("s");
        SessionEventRecorder recorder = new SessionEventRecorder(log);
        recorder.assistantMessage("", List.of());
        recorder.toolCall("missing", "Read", Map.of());
        assertThrows(ProjectionException.class, () -> ModelHistoryProjection.project(log.events()));

        InMemorySessionEventLog orphanLog = new InMemorySessionEventLog("o");
        new SessionEventRecorder(orphanLog).toolResult("orphan", "Read", "x", false, 0);
        assertThrows(ProjectionException.class,
                () -> ModelHistoryProjection.project(orphanLog.events()));
    }

    @Test
    void compactionRecoveryAndTelemetryFoldWithoutMutatingEvents() throws Exception {
        InMemorySessionEventLog log = new InMemorySessionEventLog("s");
        SessionEventRecorder recorder = new SessionEventRecorder(log);
        recorder.userMessage("old");
        recorder.record(EventTypes.SKILL_INVOKED, false, Map.of("name", "review",
                "version", "a".repeat(64), "body", "review SOP",
                "allowed_tools", List.of("ReadFile")));
        recorder.record(EventTypes.PLAN_CHANGED, false, Map.of("content", "plan-v2"));
        recorder.record(EventTypes.COMPACTION_SUMMARY, false,
                Map.of("summary", "summary", "keep",
                        List.of(Map.of("role", "assistant", "content", "recent"))));
        recorder.record(EventTypes.SUBAGENT_STATUS, false,
                Map.of("subagent_id", "child", "status", "running"));
        recorder.usage(100, 20, 0, 0);
        recorder.retry("rate", 5);
        int eventCount = log.events().size();

        ConversationManager compacted = ModelHistoryProjection.project(log.events());
        RecoveryProjection.State recovery = RecoveryProjection.project(log.events());
        TelemetryProjection.Telemetry telemetry = TelemetryProjection.project(log.events());

        assertEquals(List.of("summary", "recent"), compacted.getMessages().stream()
                .map(message -> message.getContent()).toList());
        assertEquals("plan-v2", recovery.plan());
        assertTrue(recovery.activeSkills().contains("review"));
        assertEquals("review SOP", recovery.activeSkillStates().get("review").body());
        assertEquals("running", recovery.subagents().get("child"));
        assertEquals(100, telemetry.inputTokens());
        assertEquals(1, telemetry.retries());
        assertEquals(eventCount, log.events().size());
    }

    @Test
    void conversationSnapshotRoundTripIsRequestEquivalent() {
        ConversationManager original = new ConversationManager();
        original.addUserMessage("hello");
        original.addAssistantFull("", List.of(),
                List.of(new ToolUseBlock("c", "Read", Map.of("path", "x"))));
        original.addToolResultsMessage(List.of(new ToolResultBlock("c", "ok", false)));

        ConversationManager rebuilt = ConversationSnapshot.decode(ConversationSnapshot.encode(original));

        assertEquals(ConversationSnapshot.encode(original), ConversationSnapshot.encode(rebuilt));
    }

    private static Map<String, Object> toolSchema(String name) {
        return Map.of("name", name, "input_schema", Map.of("type", "object"));
    }
}
