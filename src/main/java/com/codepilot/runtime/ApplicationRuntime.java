package com.codepilot.runtime;

import com.codepilot.runtime.plugin.ServiceScope;
import com.codepilot.runtime.spi.HealthSnapshot;

import java.util.Map;
import java.util.List;

/** Stable facade exposed to TUI/CLI; capability implementations stay behind plugins. */
public interface ApplicationRuntime extends AutoCloseable {
    SessionView startSession(String profileId, String agentId);
    SessionView submit(String sessionId, String input);
    SessionView cancel(String sessionId, String reason);
    SessionView status(String sessionId);
    ConfigSnapshot config();
    Map<String, HealthSnapshot> health();
    List<PluginView> pluginViews();
    ServiceScope globalScope();
    @Override void close() throws Exception;

    record SessionView(String id, String state, String message) {
        public SessionView {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("session id is required");
            state = state == null ? "UNKNOWN" : state;
            message = message == null ? "" : message;
        }
    }

    /** Presentation-only plugin state; no plugin-kernel types cross the application boundary. */
    record PluginView(String id, String version, String state, List<String> requires,
                      String failureReason, String source,
                      List<String> offers, List<String> capabilityRequirements,
                      List<String> bindings, int inFlight,
                      int automaticRetryAttempts, long nextRetryAtMillis) {
        public PluginView(String id, String version, String state, List<String> requires,
                          String failureReason) {
            this(id, version, state, requires, failureReason, "",
                    List.of(), List.of(), List.of(), 0, 0, 0);
        }

        public PluginView {
            id = id == null ? "" : id;
            version = version == null ? "" : version;
            state = state == null ? "UNKNOWN" : state;
            requires = requires == null ? List.of() : List.copyOf(requires);
            failureReason = failureReason == null ? "" : failureReason;
            source = source == null ? "" : source;
            offers = offers == null ? List.of() : List.copyOf(offers);
            capabilityRequirements = capabilityRequirements == null
                    ? List.of() : List.copyOf(capabilityRequirements);
            bindings = bindings == null ? List.of() : List.copyOf(bindings);
            if (inFlight < 0 || automaticRetryAttempts < 0 || nextRetryAtMillis < 0) {
                throw new IllegalArgumentException("plugin diagnostics must be non-negative");
            }
        }
    }
}
