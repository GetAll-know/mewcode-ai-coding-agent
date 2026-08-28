package com.codepilot.session.event;

import com.codepilot.conversation.ConversationManager;
import com.codepilot.session.event.projection.ModelHistoryProjection;
import com.codepilot.session.event.projection.ProjectionException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Chooses the canonical event file first and falls back to the legacy read-only adapter. */
public final class SessionEventRepository {
    private SessionEventRepository() { }

    public static Path sessionsDir(String workDir) {
        return Path.of(workDir, ".codepilot", "sessions");
    }

    public static Path eventPath(String workDir, String sessionId) {
        return sessionsDir(workDir).resolve(sessionId + ".events.jsonl");
    }

    public static JsonlSessionStore create(String workDir, String sessionId)
            throws SessionPersistenceException, SessionEventValidationException {
        return JsonlSessionStore.create(eventPath(workDir, sessionId), sessionId);
    }

    public static List<SessionEvent> read(String workDir, String sessionId)
            throws IOException, SessionEventValidationException {
        Path eventPath = eventPath(workDir, sessionId);
        if (Files.isRegularFile(eventPath)) {
            return JsonlSessionStore.readEvents(eventPath, sessionId);
        }
        return LegacySessionAdapter.read(workDir, sessionId);
    }

    public static ConversationManager rebuild(String workDir, String sessionId)
            throws IOException, SessionEventValidationException, ProjectionException {
        return ModelHistoryProjection.project(read(workDir, sessionId));
    }

    public static boolean isCanonical(String workDir, String sessionId) {
        return Files.isRegularFile(eventPath(workDir, sessionId));
    }
}
