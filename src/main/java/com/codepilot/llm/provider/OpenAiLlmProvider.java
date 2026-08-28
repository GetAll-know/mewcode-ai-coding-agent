package com.codepilot.llm.provider;

import com.codepilot.config.ProviderConfig;
import com.codepilot.llm.LlmClient;
import com.codepilot.llm.OpenAiClient;

public final class OpenAiLlmProvider extends AbstractConfiguredLlmProvider {
    public OpenAiLlmProvider(ProviderConfig config) { super(config, "openai"); }
    public LlmCapabilities capabilities() {
        return new LlmCapabilities(true, true, config.isThinking(), true);
    }
    public LlmClient createClient(String systemPrompt) { return new OpenAiClient(config, systemPrompt); }
}
