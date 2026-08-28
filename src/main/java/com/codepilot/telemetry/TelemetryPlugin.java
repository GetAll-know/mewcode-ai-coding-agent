package com.codepilot.telemetry;

import com.codepilot.runtime.plugin.CodePilotPlugin;
import com.codepilot.runtime.plugin.CapabilityKey;
import com.codepilot.runtime.plugin.CapabilityManifest;
import com.codepilot.runtime.plugin.CapabilityOffer;
import com.codepilot.runtime.plugin.PluginContext;
import com.codepilot.runtime.plugin.PluginDescriptor;
import com.codepilot.runtime.plugin.Registration;
import com.codepilot.runtime.plugin.ScopeType;
import com.codepilot.session.event.SessionEvent;

import java.util.Set;

public final class TelemetryPlugin implements CodePilotPlugin {
    @Override public PluginDescriptor descriptor() {
        return new PluginDescriptor("telemetry", "1.0.0", Set.of(), Set.of(),
                Set.of(ScopeType.GLOBAL, ScopeType.PROFILE), Void.class);
    }
    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(new CapabilityOffer(
                        CapabilityKey.of(TelemetryCollector.class), "1.0.0", true)), Set.of()));
    }
    @Override public Registration mount(PluginContext context) {
        var collector = new TelemetryCollector();
        context.registerSingleton(TelemetryCollector.class, collector);
        context.subscribe(SessionEvent.class, collector::accept);
        context.subscribe(PluginLifecycleEvent.class, collector::accept);
        context.subscribe(EvolutionRuntimeEvent.class, collector::accept);
        context.subscribe(CanaryRuntimeEvent.class, collector::accept);
        return Registration.noop();
    }
}
