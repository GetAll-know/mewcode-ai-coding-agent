package com.codepilot.runtime.plugin;

import java.util.List;
import java.util.Map;

public record DynamicRuntimeSnapshot(long reconciliationVersion,
                                     long capabilitySnapshotVersion,
                                     boolean stable,
                                     Map<String, DynamicPluginStatus> plugins,
                                     List<String> activePluginIds) {
    public DynamicRuntimeSnapshot(long reconciliationVersion, boolean stable,
                                  Map<String, DynamicPluginStatus> plugins,
                                  List<String> activePluginIds) {
        this(reconciliationVersion, 0, stable, plugins, activePluginIds);
    }

    public DynamicRuntimeSnapshot {
        if (reconciliationVersion < 0 || capabilitySnapshotVersion < 0) {
            throw new IllegalArgumentException("runtime snapshot versions must be non-negative");
        }
        plugins = plugins == null ? Map.of() : Map.copyOf(plugins);
        activePluginIds = activePluginIds == null ? List.of() : List.copyOf(activePluginIds);
    }
}
