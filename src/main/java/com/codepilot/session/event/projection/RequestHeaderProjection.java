package com.codepilot.session.event.projection;

import com.fasterxml.jackson.databind.JsonNode;
import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.SessionEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class RequestHeaderProjection {
    public record RequestHeader(
            String requestId, String model, String protocol, String systemPrompt,
            List<JsonNode> messages, List<JsonNode> tools, List<String> contextEventIds) { }

    private RequestHeaderProjection() { }

    public static Optional<RequestHeader> latest(List<? extends SessionEvent> events) {
        RequestHeader latest = null;
        for (SessionEvent event : events) {
            if (!EventTypes.REQUEST_HEADER.equals(event.type())) continue;
            JsonNode data = event.data();
            List<JsonNode> tools = new ArrayList<>();
            data.path("tools").forEach(tools::add);
            List<JsonNode> messages = new ArrayList<>();
            data.path("messages").forEach(messages::add);
            List<String> contextIds = new ArrayList<>();
            data.path("context_event_ids").forEach(value -> contextIds.add(value.asText()));
            latest = new RequestHeader(
                    data.path("request_id").asText(""), data.path("model").asText(""),
                    data.path("protocol").asText(""), data.path("system_prompt").asText(""),
                    List.copyOf(messages), List.copyOf(tools), List.copyOf(contextIds));
        }
        return Optional.ofNullable(latest);
    }
}
