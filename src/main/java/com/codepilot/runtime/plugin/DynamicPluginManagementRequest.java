package com.codepilot.runtime.plugin;

/** Authenticated host-management metadata; never carries plugin code or configuration. */
public record DynamicPluginManagementRequest(String requestId, String callerId,
                                             String pluginId, boolean confirmed) {
    private static final String SAFE_ID = "[A-Za-z0-9._:-]{1,128}";

    public DynamicPluginManagementRequest {
        if (requestId == null || !requestId.matches(SAFE_ID)) {
            throw new IllegalArgumentException("management request id is invalid");
        }
        if (callerId == null || !callerId.matches(SAFE_ID)) {
            throw new IllegalArgumentException("management caller id is invalid");
        }
        if (pluginId == null || !pluginId.matches("[A-Za-z0-9._-]{1,128}")) {
            throw new IllegalArgumentException("management plugin id is invalid");
        }
    }

    static DynamicPluginManagementRequest trustedHost(String requestId, String pluginId) {
        String normalized = requestId != null && requestId.matches(SAFE_ID)
                ? requestId : "host-" + java.util.UUID.randomUUID();
        return new DynamicPluginManagementRequest(normalized, "host", pluginId, true);
    }
}
