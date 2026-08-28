package com.codepilot.runtime.plugin.builtin;

import com.codepilot.config.ProviderConfig;
import com.codepilot.llm.LlmClient;
import com.codepilot.runtime.plugin.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LlmProviderPluginTest {
    @Test
    void replacementFactoryRegistersClientByConfiguredQualifierWithoutUiChanges() throws Exception {
        var provider = new ProviderConfig();
        provider.setName("test-provider");
        provider.setProtocol("test");
        LlmClient replacement = (conversation, tools) -> new LinkedBlockingQueue<>();
        var plugin = new LlmProviderPlugin(provider, "base prompt", (ignored, prompt) -> replacement);
        var services = new ServiceRegistry();
        var scope = ServiceScope.global("llm-test");
        var manager = new PluginManager(services, new RuntimeEventBus(), scope);
        try {
            manager.mountAll(List.of(plugin));
            assertTrue(plugin.capabilities().offers().stream().anyMatch(offer ->
                    offer.key().contract() == LlmClient.class
                            && offer.key().qualifier().equals("test-provider")));
            assertSame(replacement, services.findSingleton(scope, LlmClient.class).orElseThrow());
            assertSame(replacement, services.findProvider(scope, LlmClient.class, "test-provider").orElseThrow());
        } finally { manager.close(); }
    }
}
