package com.codepilot.subagent;

import com.codepilot.worktree.AgentWorktree;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentToolWorktreeTest {
    @Test
    void cancellationAndFailureMessagesRetainWorktreeRecoveryLocation() {
        var result = new AgentWorktree.Result("D:/repo/.codepilot/worktrees/agent-a",
                "worktree-agent-a", "head", "D:/repo");
        assertTrue(AgentTool.retainedWorktree(result).contains(result.worktreePath()));
    }
}
