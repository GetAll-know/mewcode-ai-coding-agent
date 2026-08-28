package com.codepilot.session.event.projection;

import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.SessionEvent;

import java.util.ArrayList;
import java.util.List;

public final class TranscriptProjection {
    public record Entry(long seq, String role, String content, String callId, String toolName,
                        boolean error) { }

    private TranscriptProjection() { }

    public static List<Entry> project(List<? extends SessionEvent> events) {
        List<Entry> result = new ArrayList<>();
        for (SessionEvent event : events) {
            switch (event.type()) {
                case EventTypes.USER_MESSAGE -> result.add(new Entry(event.seq(), "user",
                        event.data().path("content").asText(""), "", "", false));
                case EventTypes.ASSISTANT_MESSAGE -> {
                    String content = event.data().path("content").asText("");
                    if (!content.isBlank()) {
                        result.add(new Entry(event.seq(), "assistant", content, "", "", false));
                    }
                }
                case EventTypes.TOOL_CALL -> result.add(new Entry(event.seq(), "tool_call", "",
                        event.data().path("call_id").asText(""),
                        event.data().path("name").asText(""), false));
                case EventTypes.TOOL_RESULT -> result.add(new Entry(event.seq(), "tool_result",
                        event.data().path("output").asText(""),
                        event.data().path("call_id").asText(""),
                        event.data().path("name").asText(""),
                        event.data().path("is_error").asBoolean(false)));
                default -> { }
            }
        }
        return List.copyOf(result);
    }
}
