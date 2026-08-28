package com.codepilot.session.event;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;

public final class EventData {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private EventData() { }

    public static ObjectNode empty() {
        return MAPPER.createObjectNode();
    }

    public static JsonNode of(Object value) {
        return value == null ? empty() : MAPPER.valueToTree(value);
    }

    public static JsonNode map(Map<String, ?> values) {
        return of(values);
    }
}
