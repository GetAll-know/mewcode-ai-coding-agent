package com.codepilot.runtime.plugin;

/** Capability-owned cancellation hook used when a lease exceeds the quiesce deadline. */
@FunctionalInterface
public interface CapabilityCancellationStrategy {
    void cancel(CancellationRequest request) throws Exception;

    static CapabilityCancellationStrategy noop() {
        return request -> { };
    }

    record CancellationRequest(String pluginId, CapabilityKey key,
                               String reason, int inFlight) {
        public CancellationRequest {
            if (pluginId == null || pluginId.isBlank()) throw new IllegalArgumentException("plugin id is required");
            if (key == null) throw new NullPointerException("capability key");
            reason = reason == null ? "" : reason;
            if (inFlight < 1) throw new IllegalArgumentException("in-flight count must be positive");
        }
    }
}
