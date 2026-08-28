package com.mewcode.llm.provider;

import com.mewcode.config.ProviderConfig;
import com.mewcode.llm.LlmClient;
import com.mewcode.llm.OpenAiCompatClient;

public final class OpenAiCompatibleLlmProvider extends AbstractConfiguredLlmProvider {
    public OpenAiCompatibleLlmProvider(ProviderConfig config) { super(config, "openai-compat"); }
    public LlmCapabilities capabilities() {
        return new LlmCapabilities(true, true, config.isThinking(), true);
    }
    public LlmClient createClient(String systemPrompt) { return new OpenAiCompatClient(config, systemPrompt); }
}
