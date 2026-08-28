package com.codepilot.runtime.plugin;

/** Stable, content-free reason code for a plugin's latest state transition. */
public enum DynamicPluginReasonCode {
    NONE,
    STATIC_ADOPTED,
    MISSING_CAPABILITY,
    DEPENDENCY_CYCLE,
    OPTIONAL_CAPABILITY_CHANGED,
    PROVIDER_DETACHED,
    PROVIDER_REPLACED,
    DETACHED,
    REPLACEMENT,
    RETRY,
    RUNTIME_CLOSED,
    ACTIVATION_FAILED,
    DEACTIVATION_FAILED,
    CLEANUP_FAILED,
    REPLACEMENT_RESTORE_FAILED,
    FORCED_ISOLATION,
    RETRY_SCHEDULED,
    RETRY_EXHAUSTED,
    AMBIGUOUS_CAPABILITY
}
