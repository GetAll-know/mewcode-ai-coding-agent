package com.codepilot.memory.v2.governance;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ManagementAuditStoreTest {
    @TempDir Path temporary;

    @Test void requiresConfirmationAndPersistsExactTarget() throws Exception {
        ManagementAuditStore store = new ManagementAuditStore(temporary.resolve("state"));
        assertThrows(IllegalArgumentException.class,
                () -> store.append("delete", "scope", "memory-id", "user", "cleanup", false));
        store.append("delete", "scope", "memory-id", "user", "cleanup", true);
        var entry = new ManagementAuditStore(temporary.resolve("state")).all().getFirst();
        assertEquals("scope", entry.scopeKey()); assertEquals("memory-id", entry.targetId()); assertTrue(entry.confirmed());
    }

    @Test void detailedAuditIsIdempotentAndKeepsRevisionOutcome() throws Exception {
        ManagementAuditStore store = new ManagementAuditStore(temporary.resolve("detailed"));
        var first = store.append("command-1", "correct", "scope", "memory-id", "user", "new evidence",
                2, 4, "superseded", true);
        var replay = store.append("command-1", "correct", "scope", "memory-id", "user", "new evidence",
                2, 4, "superseded", true);
        assertEquals(first.auditId(), replay.auditId()); assertEquals(1, store.all().size());
        assertEquals(2, first.beforeRevision()); assertEquals(4, first.afterRevision());
        assertEquals("superseded", first.outcome());
    }
}
