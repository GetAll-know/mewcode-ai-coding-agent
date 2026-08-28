package com.codepilot.evolution.activation;

import com.codepilot.evolution.governance.SessionDataGovernance;
import com.codepilot.evolution.governance.SessionTombstoneStore;
import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.JsonlSessionStore;
import com.codepilot.session.event.SessionEventRecorder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OutcomeGovernanceTest {
    @TempDir Path temp;

    @Test
    void outcomeNormalizesFreeFormFieldsBeforePersistence() {
        var outcome = new OutcomeRecorder.Outcome("session", "skill", "version",
                "route contains secret=value", false, "failure: secret=value", 10);

        assertEquals("unknown", outcome.route());
        assertEquals("unknown-failure", outcome.failureClass());
        assertFalse(outcome.toString().contains("secret=value"));
    }

    @Test
    void expiredOutcomeIsPhysicallyDeletedWithItsSessionAndTombstoned() throws Exception {
        Instant now = Instant.parse("2026-08-17T00:00:00Z");
        Path sessions = temp.resolve("sessions");
        Files.createDirectories(sessions);
        Path eventPath = sessions.resolve("outcome-session.events.jsonl");
        try (var log = JsonlSessionStore.create(eventPath, "outcome-session")) {
            new SessionEventRecorder(log).record(EventTypes.SKILL_OUTCOME, true, Map.of(
                    "skill", "inspect", "version", "v1", "route", "main",
                    "success", true, "failure_class", "", "latency_ms", 12));
        }
        Files.setLastModifiedTime(eventPath, FileTime.from(now.minus(Duration.ofDays(31))));
        var tombstones = new SessionTombstoneStore(temp.resolve("tombstones.jsonl"));
        var governance = new SessionDataGovernance(sessions, tombstones, temp.resolve("audit.log"),
                Clock.fixed(now, ZoneOffset.UTC));

        assertEquals(java.util.List.of("outcome-session"),
                governance.cleanup(30, false, "retention-worker"));
        assertFalse(Files.exists(eventPath));
        assertTrue(tombstones.contains("outcome-session"));
        assertTrue(Files.readString(temp.resolve("audit.log")).contains("removed=true"));
    }
}
