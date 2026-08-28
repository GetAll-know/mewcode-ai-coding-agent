package com.codepilot.evolution.governance;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.time.*;
import static org.junit.jupiter.api.Assertions.*;

class SessionDataGovernanceTest {
    @TempDir Path temp;
    @Test void deletionWritesTombstoneBeforeRemovingEvents() throws Exception {
        Path sessions=temp.resolve("sessions"); Files.createDirectories(sessions);
        Path event=sessions.resolve("session-1.events.jsonl"); Files.writeString(event,"event");
        var tombstones=new SessionTombstoneStore(temp.resolve("tombstones.jsonl"));
        var governance=new SessionDataGovernance(sessions,tombstones,temp.resolve("audit.log"));
        assertTrue(governance.deleteSession("session-1","test","request"));
        assertTrue(tombstones.contains("session-1"));
        assertFalse(Files.exists(event));
        assertTrue(new SessionTombstoneStore(temp.resolve("tombstones.jsonl")).contains("session-1"));
    }
    @Test void retentionDryRunDoesNotDelete() throws Exception {
        Instant now=Instant.parse("2026-08-17T00:00:00Z");
        Path sessions=temp.resolve("sessions"); Files.createDirectories(sessions);
        Path event=sessions.resolve("old.events.jsonl"); Files.writeString(event,"event");
        Files.setLastModifiedTime(event,FileTime.from(now.minus(Duration.ofDays(40))));
        var governance=new SessionDataGovernance(sessions,new SessionTombstoneStore(temp.resolve("tombstones.jsonl")),temp.resolve("audit.log"),Clock.fixed(now,ZoneOffset.UTC));
        assertEquals(java.util.List.of("old"),governance.cleanup(30,true,"test"));
        assertTrue(Files.exists(event));
        assertTrue(Files.readString(temp.resolve("audit.log")).contains("dryRun=true"));
    }
    @Test void retentionUsesInjectedClockAcrossWallClockChanges() throws Exception {
        Path sessions=temp.resolve("clock-sessions"); Files.createDirectories(sessions);
        Path event=sessions.resolve("boundary.events.jsonl"); Files.writeString(event,"event");
        Files.setLastModifiedTime(event,FileTime.from(Instant.parse("2026-07-20T00:00:00Z")));
        var before=new SessionDataGovernance(sessions,new SessionTombstoneStore(temp.resolve("clock-tombstones.jsonl")),temp.resolve("clock-audit.log"),Clock.fixed(Instant.parse("2026-08-17T00:00:00Z"),ZoneOffset.UTC));
        assertTrue(before.cleanup(30,true,"test").isEmpty());
        var after=new SessionDataGovernance(sessions,new SessionTombstoneStore(temp.resolve("clock-tombstones.jsonl")),temp.resolve("clock-audit.log"),Clock.fixed(Instant.parse("2026-08-21T00:00:00Z"),ZoneOffset.UTC));
        assertEquals(java.util.List.of("boundary"),after.cleanup(30,true,"test"));
    }
}
