package com.codepilot.runtime.spi;

import com.codepilot.config.ProviderConfig;
import com.codepilot.llm.LlmClient;

@FunctionalInterface
public interface LlmClientFactory {
    LlmClient create(ProviderConfig provider, String systemPrompt);
}
