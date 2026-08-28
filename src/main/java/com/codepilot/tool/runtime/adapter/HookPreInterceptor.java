package com.codepilot.tool.runtime.adapter;

import com.codepilot.hook.HookEngine;
import com.codepilot.tool.runtime.PreToolDecision;
import com.codepilot.tool.runtime.PreToolInterceptor;
import com.codepilot.tool.runtime.ToolExecution;

public final class HookPreInterceptor implements PreToolInterceptor {
    private final HookEngine hooks;

    public HookPreInterceptor(HookEngine hooks) { this.hooks = hooks; }

    @Override
    public PreToolDecision decide(ToolExecution execution) {
        var result = hooks.runPreToolHooks(execution.toolName(), execution.arguments());
        return result.rejected()
                ? PreToolDecision.deny("Rejected by hook: " + result.message())
                : PreToolDecision.allow();
    }
}
