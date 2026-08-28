package com.codepilot.llm.provider;

import com.codepilot.config.ProviderConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LlmProviderRegistryTest {
    @Test
    void adaptsAllSupportedProtocolsAndExposesCapabilitiesAndLimits() {
        var anthropic = LlmProviderRegistry.fromConfig(config("claude", "anthropic", "claude-test"));
        var openai = LlmProviderRegistry.fromConfig(config("openai", "openai", "gpt-4o"));
        var compat = LlmProviderRegistry.fromConfig(config("compat", "openai-compat", "deepseek-test"));

        assertInstanceOf(AnthropicLlmProvider.class, anthropic);
        assertInstanceOf(OpenAiLlmProvider.class, openai);
        assertInstanceOf(OpenAiCompatibleLlmProvider.class, compat);
        assertTrue(anthropic.capabilities().streaming());
        assertTrue(anthropic.capabilities().toolCalling());
        assertTrue(anthropic.capabilities().tokenUsage());
        assertEquals(128_000, openai.contextWindow());
        assertEquals(8192, compat.maxOutputTokens());
    }

    @Test
    void namedRegistryFailsLoudlyAndRegistrationOwnsVisibility() throws Exception {
        var registry = new LlmProviderRegistry();
        var provider = LlmProviderRegistry.fromConfig(config("main", "openai", "gpt-4o"));
        var registration = registry.register(provider);

        assertSame(provider, registry.require("main"));
        assertThrows(IllegalStateException.class, () -> registry.register(provider));
        assertThrows(IllegalArgumentException.class, () -> registry.require("missing"));
        registration.close();
        assertThrows(IllegalArgumentException.class, () -> registry.require("main"));
    }

    @Test
    void invalidConfigurationAndUnknownProtocolFailBeforeRouting() {
        assertThrows(IllegalArgumentException.class,
                () -> LlmProviderRegistry.fromConfig(config("bad", "unknown", "model")));
        assertThrows(IllegalArgumentException.class,
                () -> LlmProviderRegistry.fromConfig(config("bad", "openai", "")));
    }

    private static ProviderConfig config(String name, String protocol, String model) {
        var config = new ProviderConfig();
        config.setName(name);
        config.setProtocol(protocol);
        config.setModel(model);
        return config;
    }
}
