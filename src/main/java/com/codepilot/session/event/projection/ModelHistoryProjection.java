package com.codepilot.session.event.projection;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.codepilot.conversation.ConversationManager;
import com.codepilot.conversation.ThinkingBlock;
import com.codepilot.conversation.ToolResultBlock;
import com.codepilot.conversation.ToolUseBlock;
import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.SessionEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Pure fold from durable events to the exact model-visible conversation surface. */
public final class ModelHistoryProjection {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };

    private ModelHistoryProjection() { }

    public static ConversationManager project(List<? extends SessionEvent> events)
            throws ProjectionException {
        return project(events, true);
    }

    public static ConversationManager project(List<? extends SessionEvent> events, boolean requireCompletePairs)
            throws ProjectionException {
        ConversationManager conversation = new ConversationManager();
        PendingAssistant assistant = null;
        List<ToolResultBlock> results = new ArrayList<>();
        LinkedHashMap<String, String> calls = new LinkedHashMap<>();
        Set<String> resolved = new LinkedHashSet<>();

        for (SessionEvent event : events) {
            switch (event.type()) {
                case EventTypes.REQUEST_CONTEXT -> {
                    assistant = flushAssistant(conversation, assistant);
                    flushResults(conversation, results);
                    if (requireCompletePairs) ensureResolved(calls, resolved);
                    conversation = com.codepilot.session.event.ConversationSnapshot.decode(
                            event.data().path("messages"));
                    calls.clear();
                    resolved.clear();
                }
                case EventTypes.COMPACTION_SUMMARY -> {
                    assistant = flushAssistant(conversation, assistant);
                    flushResults(conversation, results);
                    if (requireCompletePairs) ensureResolved(calls, resolved);
                    conversation = compactedConversation(event.data());
                    calls.clear();
                    resolved.clear();
                }
                case EventTypes.USER_MESSAGE -> {
                    assistant = flushAssistant(conversation, assistant);
                    flushResults(conversation, results);
                    conversation.addUserMessage(requiredText(event, "content"));
                }
                case EventTypes.CONTEXT_INJECTED -> {
                    assistant = flushAssistant(conversation, assistant);
                    flushResults(conversation, results);
                    // Memory V2 deliberately persists only injection metadata. The following
                    // request/context snapshot is the canonical replay surface for its body.
                    if (event.data().path("content").isTextual()) {
                        conversation.addSystemReminder(requiredText(event, "content"));
                    } else if (!"memory-v2".equals(event.data().path("source").asText())) {
                        throw new ProjectionException(event.type() + " at seq " + event.seq()
                                + " requires string field 'content'");
                    }
                }
                case EventTypes.ASSISTANT_MESSAGE -> {
                    assistant = flushAssistant(conversation, assistant);
                    flushResults(conversation, results);
                    assistant = new PendingAssistant(text(event.data(), "content", ""),
                            thinking(event.data()), new ArrayList<>());
                }
                case EventTypes.TOOL_CALL -> {
                    flushResults(conversation, results);
                    if (assistant == null) {
                        throw new ProjectionException("tool/call without assistant/message at seq " + event.seq());
                    }
                    String callId = requiredText(event, "call_id");
                    if (calls.putIfAbsent(callId, requiredText(event, "name")) != null) {
                        throw new ProjectionException("duplicate tool call id '" + callId + "'");
                    }
                    Map<String, Object> args = MAPPER.convertValue(event.data().path("arguments"), MAP_TYPE);
                    assistant.toolUses.add(new ToolUseBlock(callId, calls.get(callId), args));
                }
                case EventTypes.TOOL_RESULT -> {
                    assistant = flushAssistant(conversation, assistant);
                    String callId = requiredText(event, "call_id");
                    if (!calls.containsKey(callId)) {
                        throw new ProjectionException("tool/result without call '" + callId + "'");
                    }
                    if (!resolved.add(callId)) {
                        throw new ProjectionException("duplicate tool result for '" + callId + "'");
                    }
                    results.add(new ToolResultBlock(callId,
                            text(event.data(), "output", ""),
                            event.data().path("is_error").asBoolean(false)));
                }
                default -> { }
            }
        }
        flushAssistant(conversation, assistant);
        flushResults(conversation, results);
        if (requireCompletePairs) ensureResolved(calls, resolved);
        return conversation;
    }

    private static void ensureResolved(Map<String, String> calls, Set<String> resolved)
            throws ProjectionException {
        if (!calls.keySet().equals(resolved)) {
            Set<String> missing = new LinkedHashSet<>(calls.keySet());
            missing.removeAll(resolved);
            throw new ProjectionException("tool calls missing results: " + missing);
        }
    }

    private static PendingAssistant flushAssistant(
            ConversationManager conversation, PendingAssistant assistant) {
        if (assistant != null) {
            conversation.addAssistantFull(assistant.content, assistant.thinking,
                    List.copyOf(assistant.toolUses));
        }
        return null;
    }

    private static void flushResults(
            ConversationManager conversation, List<ToolResultBlock> results) {
        if (!results.isEmpty()) {
            conversation.addToolResultsMessage(List.copyOf(results));
            results.clear();
        }
    }

    private static ConversationManager compactedConversation(JsonNode data) throws ProjectionException {
        ConversationManager compacted = new ConversationManager();
        compacted.addUserMessage(requiredText(data, "summary", "compaction/summary"));
        JsonNode keep = data.path("keep");
        if (keep.isArray()) {
            for (JsonNode message : keep) {
                String role = text(message, "role", "user");
                String content = text(message, "content", "");
                if ("assistant".equals(role)) compacted.addAssistantMessage(content);
                else compacted.addUserMessage(content);
            }
        }
        return compacted;
    }

    private static List<ThinkingBlock> thinking(JsonNode data) {
        List<ThinkingBlock> result = new ArrayList<>();
        JsonNode values = data.path("thinking");
        if (values.isArray()) {
            for (JsonNode value : values) {
                result.add(new ThinkingBlock(text(value, "thinking", ""),
                        text(value, "signature", "")));
            }
        }
        return result;
    }

    private static String requiredText(SessionEvent event, String field) throws ProjectionException {
        return requiredText(event.data(), field, event.type() + " at seq " + event.seq());
    }

    private static String requiredText(JsonNode data, String field, String location)
            throws ProjectionException {
        JsonNode value = data.path(field);
        if (!value.isTextual()) {
            throw new ProjectionException(location + " requires string field '" + field + "'");
        }
        return value.asText();
    }

    private static String text(JsonNode data, String field, String fallback) {
        JsonNode value = data.path(field);
        return value.isTextual() ? value.asText() : fallback;
    }

    private static final class PendingAssistant {
        private final String content;
        private final List<ThinkingBlock> thinking;
        private final List<ToolUseBlock> toolUses;

        private PendingAssistant(String content, List<ThinkingBlock> thinking,
                                 List<ToolUseBlock> toolUses) {
            this.content = content;
            this.thinking = thinking;
            this.toolUses = toolUses;
        }
    }
}
