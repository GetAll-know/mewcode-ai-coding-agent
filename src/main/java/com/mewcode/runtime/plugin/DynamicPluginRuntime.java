package com.mewcode.runtime.plugin;

public interface DynamicPluginRuntime extends AutoCloseable {
    DynamicPluginStatus attach(MewCodePlugin plugin, Object config) throws Exception;

    default DynamicPluginStatus attach(DynamicPluginManagementRequest request,
                                       MewCodePlugin plugin, Object config) throws Exception {
        return attach(request.requestId(), plugin, config);
    }

    default DynamicPluginStatus attach(String requestId, MewCodePlugin plugin, Object config)
            throws Exception {
        return attach(plugin, config);
    }

    DynamicPluginStatus retry(String pluginId) throws Exception;

    default DynamicPluginStatus retry(DynamicPluginManagementRequest request,
                                      String pluginId) throws Exception {
        return retry(request.requestId(), pluginId);
    }

    default DynamicPluginStatus retry(String requestId, String pluginId) throws Exception {
        return retry(pluginId);
    }

    DynamicPluginStatus detach(String pluginId, DetachMode mode) throws Exception;

    default DynamicPluginStatus detach(DynamicPluginManagementRequest request,
                                       String pluginId, DetachMode mode) throws Exception {
        return detach(request.requestId(), pluginId, mode);
    }

    default DynamicPluginStatus detach(String requestId, String pluginId, DetachMode mode)
            throws Exception {
        return detach(pluginId, mode);
    }

    DynamicPluginStatus replace(String pluginId, MewCodePlugin replacement,
                                Object config) throws Exception;

    default DynamicPluginStatus replace(DynamicPluginManagementRequest request,
                                        String pluginId, MewCodePlugin replacement,
                                        Object config) throws Exception {
        return replace(request.requestId(), pluginId, replacement, config);
    }

    default DynamicPluginStatus replace(String requestId, String pluginId,
                                         MewCodePlugin replacement, Object config)
            throws Exception {
        return replace(pluginId, replacement, config);
    }

    DynamicRuntimeSnapshot snapshot();

    default DynamicRuntimeMetrics metrics() {
        return DynamicRuntimeMetrics.empty();
    }

    default java.util.List<DynamicPluginManagementAudit> managementAudit() {
        return java.util.List.of();
    }
}
