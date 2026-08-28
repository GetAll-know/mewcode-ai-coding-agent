package com.codepilot.runtime.spi;

import com.codepilot.agent.Agent;
import com.codepilot.runtime.plugin.ServiceScope;

@FunctionalInterface
public interface AgentFactory {
    Agent create(Request request) throws Exception;

    record Request(ServiceScope agentScope, String sessionId) {
        public Request {
            if (agentScope == null) throw new IllegalArgumentException("agent scope is required");
            if (sessionId == null || sessionId.isBlank()) {
                throw new IllegalArgumentException("session id is required");
            }
        }
    }
}
