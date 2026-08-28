package com.mewcode.subagent;

import com.mewcode.worktree.AgentWorktree;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentToolWorktreeTest {
    @Test
    void cancellationAndFailureMessagesRetainWorktreeRecoveryLocation() {
        var result = new AgentWorktree.Result("D:/repo/.mewcode/worktrees/agent-a",
                "worktree-agent-a", "head", "D:/repo");
        assertTrue(AgentTool.retainedWorktree(result).contains(result.worktreePath()));
    }
}
