package com.codepilot.session.event;

import com.fasterxml.jackson.databind.JsonNode;

public sealed interface SessionEvent permits SessionEventEnvelope {
    int FORMAT_VERSION = 1;

    int formatVersion();
    String sessionId();
    long seq();
    long time();
    String type();
    boolean ignorable();
    JsonNode data();
}
