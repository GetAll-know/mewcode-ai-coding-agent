package com.mewcode.runtime.spi;

import com.mewcode.runtime.plugin.ServiceScope;

public interface PromptContributor {
    String id();
    int order();
    String contribute(ServiceScope agentScope) throws Exception;
}
