package com.codepilot.worktree;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class WorktreeConflictDetectorTest {
    @Test
    void allowsDisjointWriteSets() {
        var report = WorktreeConflictDetector.detect(List.of(
                new WorktreeConflictDetector.ChangeSet("agent-a", Set.of("src/A.java"), true),
                new WorktreeConflictDetector.ChangeSet("agent-b", Set.of("src/B.java"), true)));

        assertTrue(report.safeToMerge());
        assertTrue(report.inspectionComplete());
        assertTrue(report.conflictingPaths().isEmpty());
    }

    @Test
    void blocksOverlappingWriteSetsAndListsParticipants() {
        var report = WorktreeConflictDetector.detect(List.of(
                new WorktreeConflictDetector.ChangeSet("agent-a", Set.of("src/A.java", "README.md"), true),
                new WorktreeConflictDetector.ChangeSet("agent-b", Set.of("src\\A.java"), true),
                new WorktreeConflictDetector.ChangeSet("agent-c", Set.of("src/C.java"), true)));

        assertFalse(report.safeToMerge());
        assertEquals(List.of("agent-a", "agent-b"), report.conflictingPaths().get("src/A.java"));
    }

    @Test
    void failsClosedWhenInspectionIsIncomplete() {
        var report = WorktreeConflictDetector.detect(List.of(
                new WorktreeConflictDetector.ChangeSet("agent-a", Set.of(), false)));

        assertFalse(report.safeToMerge());
        assertFalse(report.inspectionComplete());
    }
}
