package com.codepilot.telemetry;

import com.codepilot.runtime.plugin.PluginState;

public record PluginLifecycleEvent(long time, String pluginId, PluginState state,
                                   String failureReason, String profileId,
                                   String agentId, String sessionId) {
    public PluginLifecycleEvent(long time, String pluginId, PluginState state, String failureReason) {
        this(time, pluginId, state, failureReason, "", "", "");
    }
    public PluginLifecycleEvent {
        pluginId = com.codepilot.security.SensitiveText.limited(pluginId);
        failureReason = com.codepilot.security.SensitiveText.limited(failureReason);
        profileId = com.codepilot.security.SensitiveText.limited(profileId);
        agentId = com.codepilot.security.SensitiveText.limited(agentId);
        sessionId = com.codepilot.security.SensitiveText.limited(sessionId);
    }
}
