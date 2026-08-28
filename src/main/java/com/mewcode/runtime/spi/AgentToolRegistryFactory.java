package com.mewcode.runtime.spi;

import com.mewcode.runtime.plugin.Registration;
import com.mewcode.runtime.plugin.ServiceScope;
import com.mewcode.tool.Tool;
import com.mewcode.tool.ToolRegistry;

import java.util.List;

/** Creates and owns one concrete tool set for each Agent scope. */
public interface AgentToolRegistryFactory {
    ToolSet create(ServiceScope agentScope) throws Exception;

    Registration publishDynamic(String sourceId, List<? extends Tool> tools);

    record ToolSet(ToolRegistry registry, Registration closeRegistration) implements AutoCloseable {
        public ToolSet {
            if (registry == null) throw new IllegalArgumentException("tool registry is required");
            closeRegistration = closeRegistration == null ? Registration.noop() : closeRegistration;
        }

        @Override
        public void close() throws Exception {
            closeRegistration.close();
        }
    }
}
