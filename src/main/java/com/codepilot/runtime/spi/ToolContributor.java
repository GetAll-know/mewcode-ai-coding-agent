package com.codepilot.runtime.spi;

import com.codepilot.runtime.plugin.ServiceScope;
import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolRegistry;
import java.util.List;
import java.util.Set;

public interface ToolContributor {
    String id();
    default int order() { return 0; }
    Set<com.codepilot.tool.ToolCategory> requestedPermissions();
    default List<? extends Tool> contribute(ServiceScope agentScope) throws Exception {
        return List.of();
    }
    default List<? extends Tool> contribute(Context context) throws Exception {
        return contribute(context.agentScope());
    }

    record Context(ServiceScope agentScope, ToolRegistry registry) {
        public Context {
            if (agentScope == null || agentScope.type() != com.codepilot.runtime.plugin.ScopeType.AGENT) {
                throw new IllegalArgumentException("Agent tool contribution requires an Agent scope");
            }
            if (registry == null) throw new IllegalArgumentException("tool registry is required");
        }
    }
}
