package com.codepilot.runtime.spi;

import com.codepilot.runtime.plugin.ServiceScope;

public interface PromptContributor {
    String id();
    int order();
    String contribute(ServiceScope agentScope) throws Exception;
}
