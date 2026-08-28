package com.codepilot.worktree;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;

class AgentWorktreeFailureTest {
    @TempDir Path tempDir;

    @Test
    void creationFailureIsReportedWithoutPretendingWorktreeExists() {
        Path missingRepository = tempDir.resolve("missing-repository");
        assertThrows(Exception.class,
                () -> AgentWorktree.create("agent-test", missingRepository.toString(), List.of()));
    }
}
