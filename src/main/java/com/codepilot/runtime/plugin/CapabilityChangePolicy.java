package com.codepilot.runtime.plugin;

/** Whether a consumer must be reactivated when an optional capability changes. */
public enum CapabilityChangePolicy {
    KEEP_ACTIVE,
    RESTART_ON_CHANGE
}
