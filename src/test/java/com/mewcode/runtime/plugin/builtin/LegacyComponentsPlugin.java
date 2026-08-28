package com.mewcode.runtime.plugin.builtin;

import com.mewcode.hook.HookEngine;
import com.mewcode.permission.PermissionChecker;
import com.mewcode.runtime.plugin.*;
import com.mewcode.tool.Tool;
import com.mewcode.tool.ToolRegistry;
import java.util.Set;

/** Test-only migration fixture retained for legacy plugin contract coverage. */
public final class LegacyComponentsPlugin implements MewCodePlugin {
    private final ToolRegistry tools;
    private final PermissionChecker permissions;
    private final HookEngine hooks;
    public LegacyComponentsPlugin(ToolRegistry tools, PermissionChecker permissions, HookEngine hooks) {
        this.tools=tools; this.permissions=permissions; this.hooks=hooks;
    }
    public PluginDescriptor descriptor() { return new PluginDescriptor("legacy-components", "1.0.0", Set.of(), Set.of(), Set.of(ScopeType.GLOBAL,ScopeType.PROFILE,ScopeType.AGENT), Void.class); }
    public Registration mount(PluginContext context) {
        if (tools != null) { context.registerSingleton(ToolRegistry.class,tools); for (Tool tool:tools.listTools()) context.registerProvider(Tool.class,tool.name(),tool); }
        if (permissions != null) context.registerSingleton(PermissionChecker.class,permissions);
        if (hooks != null) context.registerSingleton(HookEngine.class,hooks);
        return Registration.noop();
    }
}
