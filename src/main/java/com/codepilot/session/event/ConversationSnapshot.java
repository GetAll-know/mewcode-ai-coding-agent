package com.codepilot.session.event;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.codepilot.conversation.ConversationManager;
import com.codepilot.conversation.ThinkingBlock;
import com.codepilot.conversation.ToolResultBlock;
import com.codepilot.conversation.ToolUseBlock;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Stable JSON representation of the real model-visible message list. */
public final class ConversationSnapshot {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ConversationSnapshot() { }

    public static ArrayNode encode(ConversationManager conversation) {
        ArrayNode messages = MAPPER.createArrayNode();
        for (var message : conversation.getMessages()) {
            ObjectNode value = messages.addObject();
            value.put("role", message.getRole());
            value.put("content", message.getContent() == null ? "" : message.getContent());
            ArrayNode thinking = value.putArray("thinking");
            if (message.getThinkingBlocks() != null) {
                for (ThinkingBlock block : message.getThinkingBlocks()) {
                    ObjectNode item = thinking.addObject();
                    item.put("thinking", block.thinking());
                    item.put("signature", block.signature());
                }
            }
            ArrayNode uses = value.putArray("tool_uses");
            if (message.getToolUses() != null) {
                for (ToolUseBlock use : message.getToolUses()) {
                    ObjectNode item = uses.addObject();
                    item.put("call_id", use.toolUseId());
                    item.put("name", use.toolName());
                    item.set("arguments", EventData.of(use.arguments()));
                }
            }
            ArrayNode results = value.putArray("tool_results");
            if (message.getToolResults() != null) {
                for (ToolResultBlock result : message.getToolResults()) {
                    ObjectNode item = results.addObject();
                    item.put("call_id", result.toolUseId());
                    item.put("output", result.content());
                    item.put("is_error", result.isError());
                }
            }
        }
        return messages;
    }

    public static ConversationManager decode(JsonNode messages) {
        ConversationManager conversation = new ConversationManager();
        if (!messages.isArray()) return conversation;
        for (JsonNode message : messages) {
            String role = message.path("role").asText("user");
            String content = message.path("content").asText("");
            List<ThinkingBlock> thinking = new ArrayList<>();
            message.path("thinking").forEach(item -> thinking.add(new ThinkingBlock(
                    item.path("thinking").asText(""), item.path("signature").asText(""))));
            List<ToolUseBlock> uses = new ArrayList<>();
            message.path("tool_uses").forEach(item -> {
                Map<String, Object> args = MAPPER.convertValue(item.path("arguments"), Map.class);
                uses.add(new ToolUseBlock(item.path("call_id").asText(""),
                        item.path("name").asText(""), new LinkedHashMap<>(args)));
            });
            List<ToolResultBlock> results = new ArrayList<>();
            message.path("tool_results").forEach(item -> results.add(new ToolResultBlock(
                    item.path("call_id").asText(""), item.path("output").asText(""),
                    item.path("is_error").asBoolean(false))));
            if (!results.isEmpty()) conversation.addToolResultsMessage(results);
            else if ("assistant".equals(role)) conversation.addAssistantFull(content, thinking, uses);
            else conversation.addUserMessage(content);
        }
        return conversation;
    }
}
