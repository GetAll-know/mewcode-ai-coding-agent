package com.codepilot.session.event;

import com.codepilot.session.SessionManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacySessionAdapterTest {

    @TempDir
    Path tempDir;

    @Test
    void legacyConversionIsLossyAndDoesNotInventUnavailableFacts() throws Exception {
        SessionManager.saveMessage(tempDir.toString(), "legacy", "user", "question");
        SessionManager.saveMessage(tempDir.toString(), "legacy", "assistant", "answer");
        SessionManager.saveCompactBoundary(tempDir.toString(), "legacy", "summary",
                List.of(new SessionManager.KeepMessage("assistant", "recent")));

        List<SessionEvent> events = LegacySessionAdapter.read(tempDir.toString(), "legacy");
        Set<String> types = events.stream().map(SessionEvent::type).collect(java.util.stream.Collectors.toSet());

        assertTrue(events.getFirst().data().path("lossy").asBoolean());
        assertTrue(events.getFirst().data().path("header").path("lossy").asBoolean());
        assertTrue(types.contains(EventTypes.USER_MESSAGE));
        assertTrue(types.contains(EventTypes.ASSISTANT_MESSAGE));
        assertTrue(types.contains(EventTypes.COMPACTION_SUMMARY));
        assertFalse(types.contains(EventTypes.TOOL_CALL));
        assertFalse(types.contains(EventTypes.SKILL_INVOKED));
        assertFalse(types.contains(EventTypes.USAGE_REPORTED));
        assertFalse(types.contains(EventTypes.REQUEST_HEADER));
    }

    @Test
    void sessionListPrefersCanonicalFileForDuplicateId() throws Exception {
        SessionManager.saveMessage(tempDir.toString(), "same", "user", "legacy-first");
        try (JsonlSessionStore store = SessionEventRepository.create(tempDir.toString(), "same")) {
            SessionEventRecorder recorder = new SessionEventRecorder(store);
            recorder.sessionStarted(new SessionHeader(1, tempDir.toString(),
                    System.currentTimeMillis(), "", null, false));
            recorder.userMessage("canonical-first");
        }

        var sessions = SessionManager.listSessions(tempDir.toString());

        assertEquals(1, sessions.size());
        assertEquals("same", sessions.getFirst().id());
        assertEquals("canonical-first", sessions.getFirst().firstMessage());
        assertTrue(Files.exists(SessionEventRepository.eventPath(tempDir.toString(), "same")));
    }
}
