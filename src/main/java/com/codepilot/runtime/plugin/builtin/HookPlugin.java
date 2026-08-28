package com.codepilot.runtime.plugin.builtin;

import com.codepilot.hook.HookEngine;
import com.codepilot.runtime.plugin.*;
import java.util.Set;

public final class HookPlugin implements CodePilotPlugin {
    private final HookEngine hooks;
    public HookPlugin(HookEngine hooks) { this.hooks = hooks; }
    public HookPlugin(java.util.List<com.codepilot.config.HookConfig> configs) {
        this.hooks = new HookEngine();
        var values = configs == null ? java.util.List.<com.codepilot.config.HookConfig>of() : configs;
        this.hooks.loadHooks(values.stream().map(HookPlugin::toHook).toList());
    }
    public PluginDescriptor descriptor() { return new PluginDescriptor("hooks", "1.0.0", Set.of(), Set.of(), Set.of(ScopeType.GLOBAL, ScopeType.PROFILE, ScopeType.AGENT), Void.class); }
    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(new CapabilityOffer(CapabilityKey.of(HookEngine.class), "1.0.0", true)), Set.of()));
    }
    public Registration mount(PluginContext context) { context.registerSingleton(HookEngine.class, hooks); return Registration.noop(); }
    private static HookEngine.Hook toHook(com.codepilot.config.HookConfig config) {
        var event = switch (text(config.getEvent())) {
            case "session_end" -> HookEngine.EventName.SESSION_END;
            case "turn_start" -> HookEngine.EventName.TURN_START;
            case "turn_end" -> HookEngine.EventName.TURN_END;
            case "pre_send" -> HookEngine.EventName.PRE_SEND;
            case "post_receive" -> HookEngine.EventName.POST_RECEIVE;
            case "pre_tool_use" -> HookEngine.EventName.PRE_TOOL_USE;
            case "post_tool_use" -> HookEngine.EventName.POST_TOOL_USE;
            case "shutdown" -> HookEngine.EventName.SHUTDOWN;
            default -> HookEngine.EventName.SESSION_START;
        };
        var actionType = switch (text(config.getType())) {
            case "script" -> HookEngine.ActionType.SCRIPT;
            case "prompt" -> HookEngine.ActionType.PROMPT;
            default -> HookEngine.ActionType.COMMAND;
        };
        var action = new HookEngine.Action(actionType, config.getCommand(), config.getMessage());
        return new HookEngine.Hook(config.getId(), event, config.getCondition(), action, config.isReject());
    }
    private static String text(String value) {
        return value == null ? "" : value.toLowerCase(java.util.Locale.ROOT);
    }
}
