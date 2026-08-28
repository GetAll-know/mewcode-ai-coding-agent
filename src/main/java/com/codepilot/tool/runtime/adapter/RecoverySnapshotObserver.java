package com.codepilot.tool.runtime.adapter;

import com.codepilot.compact.RecoveryState;
import com.codepilot.tool.runtime.ToolExecution;
import com.codepilot.tool.runtime.ToolExecutionResult;
import com.codepilot.tool.runtime.ToolResultObserver;

import java.nio.file.Files;
import java.nio.file.Path;

public final class RecoverySnapshotObserver implements ToolResultObserver {
    private final RecoveryState recovery;

    public RecoverySnapshotObserver(RecoveryState recovery) { this.recovery = recovery; }

    @Override
    public void observe(ToolExecution execution, ToolExecutionResult result) throws Exception {
        if (recovery == null || result.error() || !"ReadFile".equals(execution.toolName())) return;
        Object path = execution.arguments().get("file_path");
        if (path instanceof String value && !value.isBlank()) {
            recovery.recordFileRead(value, Files.readString(Path.of(value)));
        }
    }
}
