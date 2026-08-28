package com.codepilot.llm.provider;

import com.codepilot.config.ProviderConfig;
import com.codepilot.runtime.plugin.Registration;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Named, explicitly-owned provider registry. */
public final class LlmProviderRegistry {
    private final Map<String, LlmProvider> providers = new LinkedHashMap<>();

    public synchronized Registration register(LlmProvider provider) {
        if (provider == null) throw new IllegalArgumentException("provider is required");
        if (providers.putIfAbsent(provider.id(), provider) != null) {
            throw new IllegalStateException("LLM provider already registered: " + provider.id());
        }
        return Registration.once(() -> {
            synchronized (LlmProviderRegistry.this) {
                providers.remove(provider.id(), provider);
            }
        });
    }

    public synchronized LlmProvider require(String id) {
        LlmProvider provider = providers.get(id);
        if (provider == null) throw new IllegalArgumentException("Unknown LLM provider: " + id);
        return provider;
    }

    public synchronized List<LlmProvider> list() { return List.copyOf(providers.values()); }

    public static LlmProvider fromConfig(ProviderConfig config) {
        if (config == null || config.getProtocol() == null) {
            throw new IllegalArgumentException("provider protocol is required");
        }
        return switch (config.getProtocol()) {
            case "anthropic" -> new AnthropicLlmProvider(config);
            case "openai" -> new OpenAiLlmProvider(config);
            case "openai-compat" -> new OpenAiCompatibleLlmProvider(config);
            default -> throw new IllegalArgumentException("Unknown protocol: " + config.getProtocol());
        };
    }
}
