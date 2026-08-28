package com.codepilot.tool.runtime.adapter;

import com.codepilot.tool.runtime.ToolExecution;
import com.codepilot.tool.runtime.ToolExecutionResult;
import com.codepilot.tool.runtime.ToolResultFinalizer;

public final class TruncatingResultFinalizer implements ToolResultFinalizer {
    private final int maxChars;

    public TruncatingResultFinalizer(int maxChars) { this.maxChars = maxChars; }

    @Override
    public ToolExecutionResult finalizeResult(ToolExecution execution, ToolExecutionResult result) {
        if (result.output().length() <= maxChars) return result;
        return result.withOutput(result.output().substring(0, maxChars) + "\n... (truncated)");
    }
}
