package com.mewcode.runtime.plugin;

/** Profile-local directory view for trusted plugin definitions. */
public interface PluginCatalog {
    DynamicPluginStatus attach(MewCodePlugin plugin, Object config) throws Exception;

    DynamicPluginStatus detach(String pluginId, DetachMode mode) throws Exception;

    DynamicRuntimeSnapshot snapshot();
}
