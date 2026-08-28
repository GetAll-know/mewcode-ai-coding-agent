package com.codepilot.runtime.plugin.builtin;

import com.codepilot.evolution.governance.*;
import com.codepilot.runtime.plugin.*;
import java.util.Set;

public final class DataGovernancePlugin implements CodePilotPlugin {
    private final SessionTombstoneStore tombstones;
    private final SessionDataGovernance governance;
    public DataGovernancePlugin(SessionTombstoneStore tombstones,SessionDataGovernance governance){this.tombstones=tombstones;this.governance=governance;}
    public PluginDescriptor descriptor(){return new PluginDescriptor("data-governance","1.0.0",Set.of(),Set.of(),Set.of(ScopeType.GLOBAL,ScopeType.PROFILE),Void.class);}
    @Override public CapabilityManifest capabilities(){return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
            new CapabilityManifest(Set.of(new CapabilityOffer(CapabilityKey.of(SessionTombstoneStore.class),"1.0.0",true),
                    new CapabilityOffer(CapabilityKey.of(SessionDataGovernance.class),"1.0.0",true)),Set.of()));}
    public Registration mount(PluginContext context){context.registerSingleton(SessionTombstoneStore.class,tombstones);context.registerSingleton(SessionDataGovernance.class,governance);return Registration.noop();}
}
