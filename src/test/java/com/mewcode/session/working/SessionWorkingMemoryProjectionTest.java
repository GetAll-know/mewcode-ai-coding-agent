package com.mewcode.session.working;

import com.mewcode.session.event.InMemorySessionEventLog;
import com.mewcode.session.event.SessionEventRecorder;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SessionWorkingMemoryProjectionTest {
    @Test void projectsCompactionAndVerificationWithoutOwningAnotherStore() throws Exception {
        var log = new InMemorySessionEventLog("session-a");
        var recorder = new SessionEventRecorder(log);
        recorder.record(com.mewcode.session.event.EventTypes.COMPACTION_SUMMARY, false,
                Map.of("summary", "continue memory v2"));
        recorder.record(com.mewcode.session.event.EventTypes.TOOL_RESULT, false,
                Map.of("call_id", "1", "name", "RunTests", "output", "ok", "is_error", false));

        var snapshot = SessionWorkingMemoryProjection.project(log.events());

        assertTrue(snapshot.compacted());
        assertEquals("continue memory v2", snapshot.summary());
        assertEquals("passed", snapshot.verificationState().get("RunTests"));
    }
}
