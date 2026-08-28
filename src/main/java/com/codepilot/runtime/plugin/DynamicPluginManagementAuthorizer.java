package com.codepilot.runtime.plugin;

/** Host-owned policy boundary for dynamic plugin write operations. */
@FunctionalInterface
public interface DynamicPluginManagementAuthorizer {
    void authorize(DynamicPluginManagementRequest request,
                   DynamicPluginManagementOperation operation);

    static DynamicPluginManagementAuthorizer hostOnly() {
        return (request, operation) -> {
            if (!"host".equals(request.callerId())) {
                throw new SecurityException("dynamic plugin management caller is not authorized");
            }
        };
    }
}
