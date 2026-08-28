package com.codepilot.llm.provider;

import com.codepilot.config.ProviderConfig;
import com.codepilot.llm.AnthropicClient;
import com.codepilot.llm.LlmClient;

public final class AnthropicLlmProvider extends AbstractConfiguredLlmProvider {
    public AnthropicLlmProvider(ProviderConfig config) { super(config, "anthropic"); }
    public LlmCapabilities capabilities() {
        return new LlmCapabilities(true, true, true, true);
    }
    public LlmClient createClient(String systemPrompt) { return new AnthropicClient(config, systemPrompt); }
}
