package com.mewcode.llm.provider;

import com.mewcode.config.ProviderConfig;
import com.mewcode.llm.AnthropicClient;
import com.mewcode.llm.LlmClient;

public final class AnthropicLlmProvider extends AbstractConfiguredLlmProvider {
    public AnthropicLlmProvider(ProviderConfig config) { super(config, "anthropic"); }
    public LlmCapabilities capabilities() {
        return new LlmCapabilities(true, true, true, true);
    }
    public LlmClient createClient(String systemPrompt) { return new AnthropicClient(config, systemPrompt); }
}
