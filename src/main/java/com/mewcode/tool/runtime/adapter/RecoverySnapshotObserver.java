package com.mewcode.tool.runtime.adapter;

import com.mewcode.compact.RecoveryState;
import com.mewcode.tool.runtime.ToolExecution;
import com.mewcode.tool.runtime.ToolExecutionResult;
import com.mewcode.tool.runtime.ToolResultObserver;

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
