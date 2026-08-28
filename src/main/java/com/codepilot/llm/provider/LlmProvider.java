package com.codepilot.llm.provider;

import com.codepilot.llm.LlmClient;

public interface LlmProvider {
    String id();
    String protocol();
    String model();
    int contextWindow();
    int maxOutputTokens();
    LlmCapabilities capabilities();
    LlmClient createClient(String systemPrompt);

    default void requireToolCalling() {
        if (!capabilities().toolCalling()) {
            throw new UnsupportedLlmCapabilityException(id(), "tool-calling");
        }
    }
}
