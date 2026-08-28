package com.codepilot.session.event;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

public record SessionEventEnvelope(
        @JsonProperty("format_version") int formatVersion,
        @JsonProperty("session_id") String sessionId,
        long seq,
        long time,
        String type,
        boolean ignorable,
        JsonNode data
) implements SessionEvent { }
