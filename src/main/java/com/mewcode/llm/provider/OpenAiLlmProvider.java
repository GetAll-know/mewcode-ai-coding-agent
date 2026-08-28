package com.mewcode.llm.provider;

import com.mewcode.config.ProviderConfig;
import com.mewcode.llm.LlmClient;
import com.mewcode.llm.OpenAiClient;

public final class OpenAiLlmProvider extends AbstractConfiguredLlmProvider {
    public OpenAiLlmProvider(ProviderConfig config) { super(config, "openai"); }
    public LlmCapabilities capabilities() {
        return new LlmCapabilities(true, true, config.isThinking(), true);
    }
    public LlmClient createClient(String systemPrompt) { return new OpenAiClient(config, systemPrompt); }
}
