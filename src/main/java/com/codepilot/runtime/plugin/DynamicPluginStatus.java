package com.codepilot.runtime.plugin;

import java.util.List;
import java.util.Objects;

public record DynamicPluginStatus(String id, String version, DynamicPluginState state,
                                  String reason, List<CapabilityOffer> offers,
                                  List<CapabilityRequirement> requirements,
                                  int inFlight, long activationGeneration,
                                  DynamicPluginSource source,
                                  long lastTransitionVersion,
                                  String failureType,
                                  DynamicPluginReasonCode reasonCode,
                                  DynamicPluginTrigger trigger,
                                  List<CapabilityBinding> bindings,
                                  int automaticRetryAttempts,
                                  long nextRetryAtMillis) {
    /** Compatibility constructor for callers that do not need runtime counters. */
    public DynamicPluginStatus(String id, String version, DynamicPluginState state,
                               String reason, List<CapabilityOffer> offers,
                               List<CapabilityRequirement> requirements) {
        this(id, version, state, reason, offers, requirements, 0, 0,
                DynamicPluginSource.HOST_INSTANCE, 0, "",
                DynamicPluginReasonCode.NONE, DynamicPluginTrigger.INTERNAL, List.of(), 0, 0);
    }

    public DynamicPluginStatus(String id, String version, DynamicPluginState state,
                               String reason, List<CapabilityOffer> offers,
                               List<CapabilityRequirement> requirements,
                               int inFlight, long activationGeneration) {
        this(id, version, state, reason, offers, requirements, inFlight,
                activationGeneration, DynamicPluginSource.HOST_INSTANCE, 0, "",
                DynamicPluginReasonCode.NONE, DynamicPluginTrigger.INTERNAL, List.of(), 0, 0);
    }

    public DynamicPluginStatus {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(state, "state");
        reason = reason == null ? "" : reason;
        offers = offers == null ? List.of() : List.copyOf(offers);
        requirements = requirements == null ? List.of() : List.copyOf(requirements);
        if (inFlight < 0) throw new IllegalArgumentException("in-flight count must be non-negative");
        if (activationGeneration < 0) throw new IllegalArgumentException("activation generation must be non-negative");
        Objects.requireNonNull(source, "plugin source");
        if (lastTransitionVersion < 0) {
            throw new IllegalArgumentException("last transition version must be non-negative");
        }
        failureType = failureType == null ? "" : failureType;
        Objects.requireNonNull(reasonCode, "reason code");
        Objects.requireNonNull(trigger, "trigger");
        bindings = bindings == null ? List.of() : List.copyOf(bindings);
        if (automaticRetryAttempts < 0 || nextRetryAtMillis < 0) {
            throw new IllegalArgumentException("retry diagnostics must be non-negative");
        }
    }
}
