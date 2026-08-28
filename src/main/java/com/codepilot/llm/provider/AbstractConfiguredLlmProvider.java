package com.codepilot.llm.provider;

import com.codepilot.config.ProviderConfig;

abstract class AbstractConfiguredLlmProvider implements LlmProvider {
    protected final ProviderConfig config;

    protected AbstractConfiguredLlmProvider(ProviderConfig config, String expectedProtocol) {
        if (config == null) throw new IllegalArgumentException("provider config is required");
        if (!expectedProtocol.equals(config.getProtocol())) {
            throw new IllegalArgumentException("Expected protocol '" + expectedProtocol
                    + "' but got '" + config.getProtocol() + "'");
        }
        if (config.getName() == null || config.getName().isBlank()) {
            throw new IllegalArgumentException("provider name is required");
        }
        if (config.getModel() == null || config.getModel().isBlank()) {
            throw new IllegalArgumentException("provider model is required: " + config.getName());
        }
        this.config = config;
    }

    public String id() { return config.getName(); }
    public String protocol() { return config.getProtocol(); }
    public String model() { return config.getModel(); }
    public int contextWindow() { return config.resolvedContextWindow(); }
    public int maxOutputTokens() { return config.resolvedMaxOutputTokens(); }
}
