package com.codepilot.telemetry;

import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.SessionEvent;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Event-only metrics projection. It stores counts and correlation IDs, never event payloads. */
public final class TelemetryCollector {
    private final ConcurrentHashMap<String, AtomicLong> counters = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> diagnostics = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> pluginPhaseStarted = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> requestStarted = new ConcurrentHashMap<>();

    public void accept(SessionEvent event) {
        increment("session.events"); increment("session.event." + event.type());
        switch (event.type()) {
            case EventTypes.TURN_ENDED -> increment("turn.ended");
            case EventTypes.STEP_ENDED -> increment("step.ended");
            case EventTypes.REQUEST_HEADER -> requestStarted.put(event.sessionId(), event.time());
            case EventTypes.ASSISTANT_MESSAGE, EventTypes.REQUEST_FAILED -> {
                Long started = requestStarted.remove(event.sessionId());
                if (started != null) add("llm.latency_ms", Math.max(0, event.time() - started));
            }
            case EventTypes.USAGE_REPORTED -> {
                add("llm.input_tokens", event.data().path("input_tokens").asLong());
                add("llm.output_tokens", event.data().path("output_tokens").asLong());
                add("llm.cache_read_tokens", event.data().path("cache_read_tokens").asLong());
                add("llm.cache_creation_tokens", event.data().path("cache_creation_tokens").asLong());
            }
            case EventTypes.REQUEST_RETRIED -> increment("llm.retries");
            case EventTypes.TOOL_RESULT -> {
                increment(event.data().path("is_error").asBoolean() ? "tool.error" : "tool.success");
                add("tool.latency_ms", event.data().path("elapsed_ms").asLong());
                String output = event.data().path("output").asText("").toLowerCase(java.util.Locale.ROOT);
                if (output.contains("timeout") || output.contains("timed out")) increment("tool.timeout");
                if (output.contains("cancelled") || output.contains("canceled")) increment("tool.cancelled");
            }
            default -> { }
        }
        String turn = event.data().path("turn_id").asText("");
        String step = event.data().has("step") ? event.data().path("step").asText() : "";
        String call = event.data().path("call_id").asText("");
        diagnostics.put("session", safe(event.sessionId()));
        String profile = event.data().path("profile_id").asText("");
        String agent = event.data().path("agent_id").asText("");
        if (!profile.isBlank()) diagnostics.put("profile", safe(profile));
        if (!agent.isBlank()) diagnostics.put("agent", safe(agent));
        diagnostics.put("trace", safe(event.data().path("trace_id").asText(
                event.sessionId() + ":" + event.seq())));
        if (!turn.isBlank()) diagnostics.put("turn", safe(turn));
        if (!step.isBlank()) diagnostics.put("step", safe(step));
        if (!call.isBlank()) diagnostics.put("call", safe(call));
    }

    public void accept(PluginLifecycleEvent event) {
        increment("plugin." + event.state().name().toLowerCase(java.util.Locale.ROOT));
        diagnostics.put("plugin", safe(event.pluginId()));
        if (!event.profileId().isBlank()) diagnostics.put("plugin_profile", safe(event.profileId()));
        if (!event.agentId().isBlank()) diagnostics.put("plugin_agent", safe(event.agentId()));
        if (!event.sessionId().isBlank()) diagnostics.put("plugin_session", safe(event.sessionId()));
        if (event.failureReason() != null && !event.failureReason().isBlank())
            diagnostics.put("plugin_error", safe(event.failureReason()));
        if (event.state() == com.codepilot.runtime.plugin.PluginState.MOUNTING
                || event.state() == com.codepilot.runtime.plugin.PluginState.STOPPING)
            pluginPhaseStarted.put(event.pluginId(), event.time());
        if (event.state() == com.codepilot.runtime.plugin.PluginState.ACTIVE
                || event.state() == com.codepilot.runtime.plugin.PluginState.STOPPED
                || event.state() == com.codepilot.runtime.plugin.PluginState.FAILED) {
            Long started = pluginPhaseStarted.remove(event.pluginId());
            if (started != null) add("plugin.lifecycle_latency_ms", Math.max(0, event.time() - started));
        }
    }
    public void accept(EvolutionRuntimeEvent event) {
        if ("queue".equals(event.phase()) && "depth".equals(event.status()))
            set("evolution.queue.depth", parseNonNegative(event.detail()));
        else if ("job".equals(event.phase()) && "duration_ms".equals(event.status()))
            add("evolution.job.duration_ms", parseNonNegative(event.detail()));
        else increment("evolution." + event.phase() + "." + event.status());
        diagnostics.put("evolution_profile", safe(event.profileId()));
        diagnostics.put("evolution_agent", safe(event.agentId()));
        diagnostics.put("evolution_session", safe(event.sessionId()));
        diagnostics.put("evolution_job", safe(event.jobId()));
        diagnostics.put("evolution_version", safe(event.versionId()));
        diagnostics.put("evolution_detail", safe(event.detail()));
    }
    public void accept(CanaryRuntimeEvent event) {
        increment("canary." + event.phase() + "." + event.status());
        diagnostics.put("canary_skill", safe(event.skillName()));
        diagnostics.put("canary_version", safe(event.versionId()));
    }

    public Snapshot snapshot() {
        var values = new LinkedHashMap<String, Long>();
        counters.forEach((key, value) -> values.put(key, value.get()));
        return new Snapshot(Map.copyOf(values), Map.copyOf(diagnostics));
    }
    private void increment(String key) { add(key, 1); }
    private void add(String key, long value) { counters.computeIfAbsent(key, ignored -> new AtomicLong()).addAndGet(value); }
    private void set(String key, long value) { counters.computeIfAbsent(key, ignored -> new AtomicLong()).set(value); }
    private static long parseNonNegative(String value) {
        try { return Math.max(0, Long.parseLong(value)); }
        catch (RuntimeException ignored) { return 0; }
    }
    private static String safe(String value) {
        String result = com.codepilot.security.SensitiveText.limited(value);
        return result.length() > 256 ? result.substring(0, 256) : result;
    }
    public record Snapshot(Map<String, Long> metrics, Map<String, String> diagnostics) { }
}
