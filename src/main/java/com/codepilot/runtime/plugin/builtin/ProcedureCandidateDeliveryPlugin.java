package com.codepilot.runtime.plugin.builtin;

import com.codepilot.memory.v2.outbox.ProcedureCandidateDelivery;
import com.codepilot.runtime.plugin.CapabilityKey;
import com.codepilot.runtime.plugin.CapabilityManifest;
import com.codepilot.runtime.plugin.CapabilityOffer;
import com.codepilot.runtime.plugin.CodePilotPlugin;
import com.codepilot.runtime.plugin.PluginContext;
import com.codepilot.runtime.plugin.PluginDescriptor;
import com.codepilot.runtime.plugin.Registration;
import com.codepilot.runtime.plugin.ScopeType;

import java.util.Set;

/** Publishes the optional bridge from extracted procedures to Skill evolution. */
public final class ProcedureCandidateDeliveryPlugin implements CodePilotPlugin {
    private final ProcedureCandidateDelivery delivery;

    public ProcedureCandidateDeliveryPlugin(ProcedureCandidateDelivery delivery) {
        this.delivery = java.util.Objects.requireNonNull(delivery, "procedure candidate delivery");
    }

    @Override public PluginDescriptor descriptor() {
        return new PluginDescriptor("memory-procedure-delivery", "1.0.0", Set.of(), Set.of(),
                Set.of(ScopeType.PROFILE), Void.class);
    }

    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(new CapabilityOffer(
                        CapabilityKey.of(ProcedureCandidateDelivery.class), "1.0.0", true)),
                        Set.of()));
    }

    @Override public Registration mount(PluginContext context) {
        return context.registerSingleton(ProcedureCandidateDelivery.class, delivery);
    }
}
