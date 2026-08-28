package com.codepilot.tool.runtime.adapter;

import com.codepilot.hook.HookEngine;
import com.codepilot.tool.runtime.PostToolInterceptor;
import com.codepilot.tool.runtime.ToolExecution;
import com.codepilot.tool.runtime.ToolExecutionResult;

public final class HookPostInterceptor implements PostToolInterceptor {
    private final HookEngine hooks;

    public HookPostInterceptor(HookEngine hooks) { this.hooks = hooks; }

    @Override
    public ToolExecutionResult apply(ToolExecution execution, ToolExecutionResult result) {
        hooks.runHooks(new HookEngine.HookContext(HookEngine.EventName.POST_TOOL_USE,
                execution.toolName(), execution.arguments(), null, null,
                result.error() ? result.output() : null));
        return result;
    }
}
