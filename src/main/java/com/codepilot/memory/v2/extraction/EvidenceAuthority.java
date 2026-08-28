package com.codepilot.memory.v2.extraction;

/** Authority assigned by the host to a sanitized trajectory event. */
public enum EvidenceAuthority {
    USER,
    ASSISTANT,
    TOOL,
    EXTERNAL_DOCUMENT,
    SYSTEM
}
