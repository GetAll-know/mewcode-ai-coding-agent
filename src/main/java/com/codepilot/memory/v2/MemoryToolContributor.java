package com.codepilot.memory.v2;

import com.codepilot.memory.v2.api.*;
import com.codepilot.runtime.plugin.ScopeType;
import com.codepilot.runtime.plugin.ServiceScope;
import com.codepilot.runtime.spi.SessionFactory;
import com.codepilot.runtime.spi.ToolContributor;
import com.codepilot.session.event.EventTypes;
import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolCategory;
import com.codepilot.tool.ToolResult;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Explicit user-memory write tool backed by canonical Session evidence. */
public final class MemoryToolContributor implements ToolContributor {
    private final MemoryService memory;
    private final SessionFactory sessions;
    private final Map<MemoryScope, String> scopeKeys;

    public MemoryToolContributor(MemoryService memory, SessionFactory sessions,
                                 Map<MemoryScope, String> scopeKeys) {
        this.memory = java.util.Objects.requireNonNull(memory);
        this.sessions = java.util.Objects.requireNonNull(sessions);
        this.scopeKeys = Map.copyOf(scopeKeys);
    }

    @Override public String id() { return "memory-v2"; }
    @Override public int order() { return 200; }
    @Override public Set<ToolCategory> requestedPermissions() { return Set.of(ToolCategory.WRITE); }

    @Override public List<? extends Tool> contribute(ServiceScope agentScope) {
        String sessionId = scopeId(agentScope, ScopeType.AGENT, "agent-");
        return List.of(new RememberMemoryTool(sessionId));
    }

    private final class RememberMemoryTool implements Tool {
        private final String sessionId;
        private RememberMemoryTool(String sessionId) { this.sessionId = sessionId; }
        @Override public String name() { return "RememberMemory"; }
        @Override public String description() {
            return "Persist one explicit cross-session user preference, project constraint, decision, fact, feedback, or bounded episode. Use only when the user explicitly asks to remember it or clearly establishes a durable rule.";
        }
        @Override public ToolCategory category() { return ToolCategory.WRITE; }
        @Override public Map<String, Object> schema() {
            return Map.of("name", name(), "description", description(), "input_schema", Map.of(
                    "type", "object",
                    "properties", Map.of(
                            "scope", Map.of("type", "string", "enum", List.of("USER", "PROJECT")),
                            "type", Map.of("type", "string", "enum", java.util.Arrays.stream(MemoryType.values()).map(Enum::name).toList()),
                            "title", Map.of("type", "string", "maxLength", 160),
                            "content", Map.of("type", "string", "maxLength", 2000),
                            "importance", Map.of("type", "number", "minimum", 0, "maximum", 1)),
                    "required", List.of("scope", "type", "title", "content"),
                    "additionalProperties", false));
        }
        @Override public ToolResult execute(Map<String, Object> args) {
            try {
                MemoryScope scope = MemoryScope.valueOf(text(args, "scope"));
                String scopeKey = scopeKeys.get(scope);
                if (scopeKey == null) return ToolResult.error(scope + " memory is unavailable for this project");
                MemoryType type = MemoryType.valueOf(text(args, "type"));
                String title = text(args, "title");
                String content = text(args, "content");
                double importance = number(args.get("importance"), .8);
                var log = sessions.current(sessionId).orElseThrow(() ->
                        new IllegalStateException("session is not open: " + sessionId)).log();
                var source = log.events().stream().filter(event -> EventTypes.USER_MESSAGE.equals(event.type()))
                        .reduce((left, right) -> right).orElseThrow(() ->
                                new IllegalStateException("explicit memory requires a user message event"));
                String sourceContent = source.data().path("content").asText("");
                var scan = com.codepilot.security.SensitiveText.redact(content);
                Sensitivity sensitivity = scan.hitCount() > 0 ? Sensitivity.SENSITIVE : Sensitivity.INTERNAL;
                String claimHash = hash(content);
                var evidence = new EvidenceRef("user-message:" + sessionId + ":" + source.seq(),
                        sessionId, List.of(source.seq()), "USER", "explicit-memory-v1", "",
                        hash(sourceContent), EvidenceStatus.ACTIVE);
                var result = memory.remember(new MemoryService.RememberCommand(
                        "explicit:" + sessionId + ":" + source.seq() + ":" + claimHash,
                        scope, scopeKey, type, title, content, importance, null, evidence,
                        sensitivity, Map.of("entryPoint", "RememberMemory")));
                return ToolResult.success("Memory " + result.memoryId() + " is "
                        + result.status().name().toLowerCase(java.util.Locale.ROOT) + ".");
            } catch (Exception failure) {
                return ToolResult.error(com.codepilot.security.SensitiveText.error(failure));
            }
        }
    }

    private static String text(Map<String, Object> values, String key) {
        Object value = values == null ? null : values.get(key);
        if (!(value instanceof String text) || text.isBlank()) throw new IllegalArgumentException(key + " is required");
        return text;
    }
    private static double number(Object value, double fallback) {
        if (value == null) return fallback;
        if (!(value instanceof Number number)) throw new IllegalArgumentException("importance must be a number");
        return number.doubleValue();
    }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception failure) { throw new IllegalStateException("cannot hash evidence", failure); }
    }
    private static String scopeId(ServiceScope scope, ScopeType type, String prefix) {
        for (ServiceScope current = scope; current != null; current = current.parent()) {
            if (current.type() == type) {
                return current.id().startsWith(prefix) ? current.id().substring(prefix.length()) : current.id();
            }
        }
        throw new IllegalArgumentException("agent scope is required");
    }
}
