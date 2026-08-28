package com.mewcode.runtime.spi;

import com.mewcode.config.ProviderConfig;
import com.mewcode.llm.LlmClient;

@FunctionalInterface
public interface LlmClientFactory {
    LlmClient create(ProviderConfig provider, String systemPrompt);
}
