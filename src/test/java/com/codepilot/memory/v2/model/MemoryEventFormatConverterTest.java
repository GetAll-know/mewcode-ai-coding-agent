package com.codepilot.memory.v2.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MemoryEventFormatConverterTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String OPTIONAL_LEGACY_EVENT = """
            {
              "formatVersion":0,
              "eventId":"11111111-1111-1111-1111-111111111111",
              "scopeKey":"scope",
              "sequence":1,
              "timestamp":"2026-08-17T00:00:00Z",
              "idempotencyKey":"legacy-observation-1",
              "type":"FutureObservation",
              "optional":true,
              "data":{"value":"fixed-sample"}
            }
            """;

    @Test void upgradesFixedLegacySampleToCurrentEnvelope() throws Exception {
        var converted = MemoryEventFormatConverter.convert(
                MAPPER.readTree(OPTIONAL_LEGACY_EVENT), "scope", 1, "");

        assertEquals(MemoryEventEnvelope.CURRENT_FORMAT_VERSION, converted.formatVersion());
        assertEquals("FutureObservation", converted.eventType());
        assertEquals("fixed-sample", converted.payload().path("value").asText());
        MemoryEventEnvelope.validate(converted, "scope", 1, "");
    }

    @Test void unknownOptionalLegacyEventIsAcceptedButUnknownRequiredEventFails() throws Exception {
        JsonNode optional = MAPPER.readTree(OPTIONAL_LEGACY_EVENT);
        var accepted = MemoryEventFormatConverter.convert(optional, "scope", 1, "");
        MemoryEventEnvelope.validate(accepted, "scope", 1, "");

        var required = MemoryEventFormatConverter.convert(
                OPTIONAL_LEGACY_EVENT_NODE(false), "scope", 1, "");
        assertThrows(IllegalArgumentException.class,
                () -> MemoryEventEnvelope.validate(required, "scope", 1, ""));
    }

    private static JsonNode OPTIONAL_LEGACY_EVENT_NODE(boolean optional) throws Exception {
        var value = (com.fasterxml.jackson.databind.node.ObjectNode) MAPPER.readTree(OPTIONAL_LEGACY_EVENT);
        value.put("optional", optional);
        return value;
    }
}
