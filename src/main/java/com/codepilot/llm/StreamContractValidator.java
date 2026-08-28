package com.codepilot.llm;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Runtime contract for the protocol-neutral stream consumed by the Agent.
 * Provider adapters may parse different wire formats, but they must emit the
 * same ordered event lifecycle before events reach the execution loop.
 */
public final class StreamContractValidator {
    public record Violation(String code, String message) {}

    private final String protocol;
    private final Map<String, String> activeCalls = new LinkedHashMap<>();
    private boolean terminal;

    public StreamContractValidator(String protocol) {
        this.protocol = protocol == null || protocol.isBlank() ? "unknown" : protocol;
    }

    public Optional<Violation> accept(StreamEvent event) {
        if (event == null) return violation("NULL_EVENT", "stream event is null");
        if (terminal) return violation("EVENT_AFTER_TERMINAL", "event received after stream terminal");

        return switch (event) {
            case StreamEvent.TextDelta ignored -> Optional.empty();
            case StreamEvent.ThinkingDelta ignored -> Optional.empty();
            case StreamEvent.ThinkingComplete ignored -> Optional.empty();
            case StreamEvent.ToolCallStart start -> validateStart(start);
            case StreamEvent.ToolCallDelta delta -> validateDelta(delta);
            case StreamEvent.ToolCallComplete complete -> validateComplete(complete);
            case StreamEvent.StreamEnd end -> validateEnd(end);
            case StreamEvent.Error ignored -> {
                terminal = true;
                yield Optional.empty();
            }
        };
    }

    private Optional<Violation> validateDelta(StreamEvent.ToolCallDelta event) {
        if (!blank(event.toolId())) {
            return activeCalls.containsKey(event.toolId())
                    ? Optional.empty()
                    : violation("ORPHAN_TOOL_DELTA", "tool arguments have no active id: " + event.toolId());
        }
        if (activeCalls.isEmpty()) {
            return violation("ORPHAN_TOOL_DELTA", "tool arguments arrived before ToolCallStart");
        }
        if (activeCalls.size() > 1) {
            return violation("AMBIGUOUS_TOOL_DELTA", "parallel tool arguments require a tool id");
        }
        return Optional.empty();
    }

    private Optional<Violation> validateStart(StreamEvent.ToolCallStart event) {
        if (blank(event.toolId()) || blank(event.toolName())) {
            return violation("INVALID_TOOL_START", "tool id and name must be non-blank");
        }
        if (activeCalls.putIfAbsent(event.toolId(), event.toolName()) != null) {
            return violation("DUPLICATE_TOOL_ID", "duplicate active tool id: " + event.toolId());
        }
        return Optional.empty();
    }

    private Optional<Violation> validateComplete(StreamEvent.ToolCallComplete event) {
        String expectedName = activeCalls.get(event.toolId());
        if (expectedName == null) {
            return violation("ORPHAN_TOOL_COMPLETE", "tool completed without matching start: " + event.toolId());
        }
        if (!expectedName.equals(event.toolName())) {
            return violation("TOOL_NAME_MISMATCH", "tool name changed for id " + event.toolId());
        }
        if (event.arguments() == null) {
            return violation("NULL_TOOL_ARGUMENTS", "tool arguments must not be null");
        }
        activeCalls.remove(event.toolId());
        return Optional.empty();
    }

    private Optional<Violation> validateEnd(StreamEvent.StreamEnd event) {
        if (!activeCalls.isEmpty()) {
            return violation("INCOMPLETE_TOOL_CALL", "stream ended with active tool calls: " + activeCalls.keySet());
        }
        if (event.inputTokens() < 0 || event.outputTokens() < 0
                || event.cacheReadTokens() < 0 || event.cacheCreationTokens() < 0) {
            return violation("NEGATIVE_USAGE", "token usage must be non-negative");
        }
        terminal = true;
        return Optional.empty();
    }

    private Optional<Violation> violation(String code, String message) {
        terminal = true;
        return Optional.of(new Violation(code,
                "[" + protocol + "/" + code + "] " + message));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
