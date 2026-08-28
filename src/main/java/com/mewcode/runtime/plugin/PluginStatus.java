package com.mewcode.runtime.plugin;

public record PluginStatus(PluginState state, String failureReason) {
    public PluginStatus {
        failureReason = failureReason == null ? "" : failureReason;
    }
}
