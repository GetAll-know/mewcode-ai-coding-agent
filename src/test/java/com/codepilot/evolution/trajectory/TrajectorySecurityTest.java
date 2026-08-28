package com.codepilot.evolution.trajectory;

import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.InMemorySessionEventLog;
import com.codepilot.session.event.SessionEventRecorder;
import com.codepilot.session.event.SessionHeader;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class TrajectorySecurityTest {
    @Test
    void selectsOnlyEndedOptedInAndAllowedLossiness() throws Exception {
        var log = new InMemorySessionEventLog("s");
        var recorder = new SessionEventRecorder(log);
        recorder.sessionStarted(new SessionHeader(1, ".", 1, null, null, true));
        recorder.userMessage("hello");
        assertThrows(IllegalStateException.class,
                () -> new TrajectorySource().select("s", log.events(), false));
        recorder.record(EventTypes.SESSION_ENDED, false, Map.of("status", "completed"));
        assertThrows(IllegalStateException.class,
                () -> new TrajectorySource().select("s", log.events(), false));
        assertTrue(new TrajectorySource().select("s", log.events(), true).lossy());

        var optedOut = new InMemorySessionEventLog("o");
        var out = new SessionEventRecorder(optedOut);
        out.contextInjected("evolution-opt-out", "true");
        out.record(EventTypes.SESSION_ENDED, false, Map.of());
        assertThrows(IllegalStateException.class,
                () -> new TrajectorySource().select("o", optedOut.events(), true));
    }

    @Test
    void redactsCredentialsRecursivelyAndOnlyReportsRuleVersionAndCount() throws Exception {
        var redactor = new SecretRedactor();
        var direct = redactor.redact("api_key=sk-1234567890abcdefghijkl password=hunter2");
        assertFalse(direct.text().contains("hunter2"));
        assertTrue(direct.hitCount() >= 2);
        assertEquals(SecretRedactor.RULE_VERSION, direct.ruleVersion());

        var log = new InMemorySessionEventLog("s");
        var recorder = new SessionEventRecorder(log);
        recorder.userMessage("token=super_secret_token_123456 email=person@example.com");
        recorder.toolCall("call", "Connect", Map.of("options",
                Map.of("url", "postgres://admin:secret@localhost/db")));
        recorder.toolResult("call", "Connect", "C:\\Users\\alice\\private\\config.txt", false, 1);
        recorder.record(EventTypes.SESSION_ENDED, false, Map.of());
        var selected = new TrajectorySource().select("s", log.events(), false);
        var sanitized = new TrajectorySanitizer().sanitize(selected, redactor);
        assertTrue(sanitized.hitCount() > 0);
        assertFalse(sanitized.trajectory().events().getFirst().data().toString().contains("super_secret"));
        String all = sanitized.trajectory().events().toString();
        assertFalse(all.contains("person@example.com"));
        assertFalse(all.contains("postgres://"));
        assertFalse(all.contains("alice"));
    }

    @Test
    void rejectsTrajectoryAboveConfiguredEventLimit() throws Exception {
        var log = new InMemorySessionEventLog("large");
        var recorder = new SessionEventRecorder(log);
        recorder.userMessage("one");
        recorder.assistantMessage("two", null);
        recorder.sessionEnded("completed");
        assertThrows(IllegalStateException.class,
                () -> new TrajectorySource(2).select("large", new ArrayList<>(log.events()), false));
    }
}
