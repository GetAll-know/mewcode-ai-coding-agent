package com.codepilot.runtime.plugin.builtin;

import com.codepilot.config.ProviderConfig;
import com.codepilot.llm.LlmClient;
import com.codepilot.runtime.plugin.*;
import com.codepilot.runtime.spi.LlmClientFactory;

import java.util.Set;

public final class LlmProviderPlugin implements CodePilotPlugin {
    private final ProviderConfig provider;
    private final String prompt;
    private final LlmClientFactory factory;
    public LlmProviderPlugin(ProviderConfig provider, String prompt) {
        this(provider, prompt, LlmClient::create);
    }
    public LlmProviderPlugin(ProviderConfig provider, String prompt, LlmClientFactory factory) {
        this.provider = provider; this.prompt = prompt == null ? "" : prompt;
        this.factory = java.util.Objects.requireNonNull(factory, "factory");
    }
    public PluginDescriptor descriptor() { return new PluginDescriptor("llm-provider", "1.0.0", Set.of(), Set.of(), Set.of(ScopeType.GLOBAL, ScopeType.PROFILE), Void.class); }
    @Override public CapabilityManifest capabilities() {
        var offers = new java.util.LinkedHashSet<CapabilityOffer>();
        offers.add(new CapabilityOffer(CapabilityKey.of(LlmClient.class), "1.0.0", true));
        String qualifier = provider.getName();
        if (qualifier != null && !qualifier.isBlank()) {
            offers.add(new CapabilityOffer(new CapabilityKey(LlmClient.class, qualifier),
                    "1.0.0", true));
        }
        offers.add(new CapabilityOffer(CapabilityKey.of(LlmClientFactory.class), "1.0.0", true));
        offers.add(new CapabilityOffer(CapabilityKey.of(
                com.codepilot.runtime.spi.PromptSnapshot.class), "1.0.0", true));
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(offers, Set.of()));
    }
    public Registration mount(PluginContext context) throws Exception {
        var snapshot = com.codepilot.runtime.spi.PromptAggregator.aggregate(prompt, context.scope(),
                context.providers(com.codepilot.runtime.spi.PromptContributor.class).values());
        LlmClient client = factory.create(provider, snapshot.text());
        context.registerSingleton(LlmClientFactory.class, factory);
        context.registerSingleton(com.codepilot.runtime.spi.PromptSnapshot.class, snapshot);
        context.registerSingleton(LlmClient.class, client);
        context.registerProvider(LlmClient.class, provider.getName(), client);
        return client instanceof AutoCloseable closeable ? Registration.once(closeable::close) : Registration.noop();
    }
}
