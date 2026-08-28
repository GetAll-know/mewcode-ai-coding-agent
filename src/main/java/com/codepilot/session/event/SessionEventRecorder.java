package com.codepilot.session.event;

import com.fasterxml.jackson.databind.JsonNode;
import com.codepilot.conversation.ConversationManager;
import com.codepilot.conversation.ThinkingBlock;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Typed recording facade used by Agent/TUI and later capability plugins. */
public final class SessionEventRecorder {
    private final SessionEventLog log;
    private final String profileId;
    private final String agentId;

    public SessionEventRecorder(SessionEventLog log) {
        this(log, "", "");
    }

    public SessionEventRecorder(SessionEventLog log, String profileId, String agentId) {
        this.log = java.util.Objects.requireNonNull(log, "log");
        this.profileId = profileId == null ? "" : profileId;
        this.agentId = agentId == null ? "" : agentId;
    }

    public SessionEventLog log() { return log; }

    public SessionEvent record(String type, boolean ignorable, Map<String, ?> data)
            throws SessionEventValidationException, SessionPersistenceException {
        if (profileId.isBlank() && agentId.isBlank()) return log.append(type, ignorable, EventData.map(data));
        Map<String, Object> correlated = new LinkedHashMap<>();
        if (data != null) correlated.putAll(data);
        correlated.put("profile_id", profileId);
        correlated.put("agent_id", agentId);
        correlated.put("session_id", log.sessionId());
        correlated.putIfAbsent("trace_id", log.sessionId());
        return log.append(type, ignorable, EventData.map(correlated));
    }

    public void sessionStarted(SessionHeader header)
            throws SessionEventValidationException, SessionPersistenceException {
        record(EventTypes.SESSION_STARTED, false, Map.of("header", header, "lossy", header.lossy()));
    }

    public void sessionResumed(String sourceSessionId, boolean lossy)
            throws SessionEventValidationException, SessionPersistenceException {
        record(EventTypes.SESSION_RESUMED, false,
                Map.of("source_session_id", sourceSessionId, "lossy", lossy));
    }

    public SessionEvent sessionEnded(String reason)
            throws SessionEventValidationException, SessionPersistenceException {
        String normalized = reason == null ? "" : reason.toLowerCase(java.util.Locale.ROOT);
        String status = normalized.contains("cancel") ? "cancelled"
                : normalized.contains("timeout") ? "timeout"
                : normalized.contains("fail") || normalized.contains("error") ? "failed" : "completed";
        return record(EventTypes.SESSION_ENDED, false,
                Map.of("reason", reason == null || reason.isBlank() ? "unknown" : reason,
                        "status", status));
    }

    public void userMessage(String content)
            throws SessionEventValidationException, SessionPersistenceException {
        userMessage(content, "user");
    }

    public void userMessage(String content, String source)
            throws SessionEventValidationException, SessionPersistenceException {
        record(EventTypes.USER_MESSAGE, false, Map.of("content", content,
                "message_id", java.util.UUID.randomUUID().toString(),
                "source", source == null || source.isBlank() ? "user" : source));
    }

    public void contextInjected(String source, String content)
            throws SessionEventValidationException, SessionPersistenceException {
        record(EventTypes.CONTEXT_INJECTED, false,
                Map.of("source", source, "content", content));
    }

    /** Records a memory injection fact without persisting the injected memory body. */
    public SessionEvent memoryContextInjected(String turnId, java.util.Set<String> memoryIds,
                                              int tokenCount, String policyVersion)
            throws SessionEventValidationException, SessionPersistenceException {
        return record(EventTypes.CONTEXT_INJECTED, false, Map.of(
                "source", "memory-v2",
                "turn_id", turnId == null ? "" : turnId,
                "memory_ids", memoryIds == null ? java.util.Set.of() : java.util.Set.copyOf(memoryIds),
                "token_count", tokenCount,
                "policy_version", policyVersion == null ? "" : policyVersion));
    }

    public void turnStarted(String turnId)
            throws SessionEventValidationException, SessionPersistenceException {
        record(EventTypes.TURN_STARTED, false, Map.of("turn_id", turnId));
    }

    public void turnEnded(String turnId, String status)
            throws SessionEventValidationException, SessionPersistenceException {
        record(EventTypes.TURN_ENDED, false, Map.of("turn_id", turnId, "status", status));
        log.checkpoint();
    }

    public void stepStarted(String turnId, int step)
            throws SessionEventValidationException, SessionPersistenceException {
        record(EventTypes.STEP_STARTED, false, Map.of("turn_id", turnId, "step", step));
    }

    public void stepEnded(String turnId, int step, String status)
            throws SessionEventValidationException, SessionPersistenceException {
        record(EventTypes.STEP_ENDED, false,
                Map.of("turn_id", turnId, "step", step, "status", status));
    }

    public void requestHeader(String requestId, String model, String protocol,
                              String systemPrompt, List<Map<String, Object>> tools)
            throws SessionEventValidationException, SessionPersistenceException {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("request_id", requestId);
        data.put("model", model == null ? "" : model);
        data.put("protocol", protocol == null ? "" : protocol);
        data.put("system_prompt", systemPrompt == null ? "" : systemPrompt);
        data.put("tools", tools == null ? List.of() : tools);
        data.put("context_event_ids", List.of());
        record(EventTypes.REQUEST_HEADER, false, data);
    }

    public void requestHeader(String requestId, String model, String protocol,
                              String systemPrompt, ConversationManager conversation,
                              List<Map<String, Object>> tools)
            throws SessionEventValidationException, SessionPersistenceException {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("request_id", requestId);
        data.put("model", model == null ? "" : model);
        data.put("protocol", protocol == null ? "" : protocol);
        data.put("system_prompt", systemPrompt == null ? "" : systemPrompt);
        data.put("messages", ConversationSnapshot.encode(conversation));
        data.put("tools", tools == null ? List.of() : tools);
        data.put("context_event_ids", List.of());
        record(EventTypes.REQUEST_HEADER, false, data);
    }

    public void requestContext(String requestId, ConversationManager conversation,
                               List<Map<String, Object>> tools)
            throws SessionEventValidationException, SessionPersistenceException {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("request_id", requestId);
        data.put("messages", ConversationSnapshot.encode(conversation));
        data.put("tools", tools == null ? List.of() : tools);
        record(EventTypes.REQUEST_CONTEXT, false, data);
    }

    public void assistantChunk(String text)
            throws SessionEventValidationException, SessionPersistenceException {
        record(EventTypes.ASSISTANT_CHUNK, true, Map.of("content", text));
    }

    public void assistantMessage(String text, List<ThinkingBlock> thinking)
            throws SessionEventValidationException, SessionPersistenceException {
        record(EventTypes.ASSISTANT_MESSAGE, false,
                Map.of("content", text == null ? "" : text,
                        "thinking", thinking == null ? List.of() : thinking));
    }

    public void toolCall(String callId, String name, Map<String, Object> arguments)
            throws SessionEventValidationException, SessionPersistenceException {
        record(EventTypes.TOOL_CALL, false,
                Map.of("call_id", callId, "name", name,
                        "arguments", arguments == null ? Map.of() : arguments));
    }

    public void toolResult(String callId, String name, String output,
                           boolean error, long elapsedMillis)
            throws SessionEventValidationException, SessionPersistenceException {
        record(EventTypes.TOOL_RESULT, false,
                Map.of("call_id", callId, "name", name, "output", output == null ? "" : output,
                        "is_error", error, "elapsed_ms", elapsedMillis));
    }

    public void usage(int input, int output, int cacheRead, int cacheCreation)
            throws SessionEventValidationException, SessionPersistenceException {
        record(EventTypes.USAGE_REPORTED, true,
                Map.of("input_tokens", input, "output_tokens", output,
                        "cache_read_tokens", cacheRead, "cache_creation_tokens", cacheCreation));
    }

    public void retry(String reason, long waitMs)
            throws SessionEventValidationException, SessionPersistenceException {
        record(EventTypes.REQUEST_RETRIED, false, Map.of("reason", reason, "wait_ms", waitMs));
    }

    public void requestFailed(String message)
            throws SessionEventValidationException, SessionPersistenceException {
        record(EventTypes.REQUEST_FAILED, false, Map.of("message", message == null ? "" : message));
    }

    public void flush() throws SessionPersistenceException { log.flush(); }
}
