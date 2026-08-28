package com.codepilot.runtime.plugin;

public enum DetachMode {
    REJECT_IF_REQUIRED,
    CASCADE,
    /** Explicitly forgets a failed entry whose resources could not be closed. */
    FORCE_ISOLATE
}
