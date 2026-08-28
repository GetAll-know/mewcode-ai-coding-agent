package com.codepilot.runtime.plugin;

/** External or internal trigger responsible for the latest lifecycle transition. */
public enum DynamicPluginTrigger {
    ATTACH,
    STATIC_ADOPTION,
    DEPENDENCY_CHANGE,
    DETACH,
    REPLACE,
    RETRY,
    AUTOMATIC_RETRY,
    FORCE_ISOLATION,
    CLOSE,
    INTERNAL
}
