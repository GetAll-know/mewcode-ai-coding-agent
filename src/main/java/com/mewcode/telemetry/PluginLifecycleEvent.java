package com.mewcode.telemetry;

import com.mewcode.runtime.plugin.PluginState;

public record PluginLifecycleEvent(long time, String pluginId, PluginState state,
                                   String failureReason, String profileId,
                                   String agentId, String sessionId) {
    public PluginLifecycleEvent(long time, String pluginId, PluginState state, String failureReason) {
        this(time, pluginId, state, failureReason, "", "", "");
    }
    public PluginLifecycleEvent {
        pluginId = com.mewcode.security.SensitiveText.limited(pluginId);
        failureReason = com.mewcode.security.SensitiveText.limited(failureReason);
        profileId = com.mewcode.security.SensitiveText.limited(profileId);
        agentId = com.mewcode.security.SensitiveText.limited(agentId);
        sessionId = com.mewcode.security.SensitiveText.limited(sessionId);
    }
}
