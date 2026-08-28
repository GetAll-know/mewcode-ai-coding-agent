package com.codepilot.evolution.job;

import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.InMemorySessionEventLog;
import com.codepilot.session.event.SessionEventRecorder;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DefaultSessionEligibilityPolicyTest {
    private final DefaultSessionEligibilityPolicy policy = new DefaultSessionEligibilityPolicy(false);

    @Test
    void rejectsShortMissingResultOptedOutAndLossyTrajectoriesWithStableReasons() throws Exception {
        var shortLog = new InMemorySessionEventLog("short");
        var shortRecorder = new SessionEventRecorder(shortLog);
        shortRecorder.userMessage("hello"); shortRecorder.sessionEnded("completed");
        assertEquals("trajectory-too-short", policy.evaluate("short", shortLog.events()).reason());

        var failed = new InMemorySessionEventLog("failed");
        var failedRecorder = new SessionEventRecorder(failed);
        failedRecorder.userMessage("do it");
        failedRecorder.toolCall("call", "ReadFile", Map.of());
        failedRecorder.toolResult("call", "ReadFile", "failed", true, 1);
        failedRecorder.sessionEnded("failed");
        assertEquals("no-effective-result", policy.evaluate("failed", failed.events()).reason());

        var optedOut = new InMemorySessionEventLog("opted-out");
        var optedOutRecorder = new SessionEventRecorder(optedOut);
        optedOutRecorder.contextInjected("evolution-opt-out", "true");
        optedOutRecorder.userMessage("do it"); optedOutRecorder.assistantMessage("done", null);
        optedOutRecorder.sessionEnded("completed");
        assertEquals("session-opted-out", policy.evaluate("opted-out", optedOut.events()).reason());

        var lossy = new InMemorySessionEventLog("lossy");
        var lossyRecorder = new SessionEventRecorder(lossy);
        lossyRecorder.record(EventTypes.SESSION_STARTED, false, Map.of("lossy", true));
        lossyRecorder.userMessage("do it"); lossyRecorder.assistantMessage("done", null);
        lossyRecorder.sessionEnded("completed");
        assertEquals("lossy-session", policy.evaluate("lossy", lossy.events()).reason());
    }

    @Test
    void acceptsCompletedTrajectoryWithARealResult() throws Exception {
        var log = new InMemorySessionEventLog("accepted");
        var recorder = new SessionEventRecorder(log);
        recorder.userMessage("inspect");
        recorder.toolCall("call", "ReadFile", Map.of());
        recorder.toolResult("call", "ReadFile", "content", false, 1);
        recorder.sessionEnded("completed");
        assertTrue(policy.evaluate("accepted", log.events()).eligible());
    }

    @Test
    void skipsTrajectoryAboveConfiguredEventLimit() throws Exception {
        var log = new InMemorySessionEventLog("large");
        var recorder = new SessionEventRecorder(log);
        recorder.userMessage("inspect");
        recorder.assistantMessage("done", null);
        recorder.sessionEnded("completed");
        assertEquals("trajectory-event-limit-exceeded",
                new DefaultSessionEligibilityPolicy(false, 2).evaluate("large", log.events()).reason());
    }
}
