package com.codepilot.llm.provider;

import com.codepilot.config.ProviderConfig;
import com.codepilot.llm.LlmClient;
import com.codepilot.llm.OpenAiCompatClient;

public final class OpenAiCompatibleLlmProvider extends AbstractConfiguredLlmProvider {
    public OpenAiCompatibleLlmProvider(ProviderConfig config) { super(config, "openai-compat"); }
    public LlmCapabilities capabilities() {
        return new LlmCapabilities(true, true, config.isThinking(), true);
    }
    public LlmClient createClient(String systemPrompt) { return new OpenAiCompatClient(config, systemPrompt); }
}
