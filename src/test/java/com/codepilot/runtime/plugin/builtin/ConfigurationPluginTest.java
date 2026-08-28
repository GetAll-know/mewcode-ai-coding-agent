package com.codepilot.runtime.plugin.builtin;

import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.runtime.ConfigSnapshot;
import com.codepilot.runtime.plugin.PluginManager;
import com.codepilot.runtime.plugin.RuntimeEventBus;
import com.codepilot.runtime.plugin.ServiceRegistry;
import com.codepilot.runtime.plugin.ServiceScope;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertSame;

class ConfigurationPluginTest {
    @Test
    void publishesTheExactValidatedImmutableSnapshot() throws Exception {
        var snapshot = new ConfigSnapshot(Map.of("enabled", List.of("configuration")),
                SkillEvolutionConfig.defaults(), "test", "fingerprint");
        var services = new ServiceRegistry();
        var scope = ServiceScope.global("configuration-test");
        try (var manager = new PluginManager(services, new RuntimeEventBus(), scope)) {
            manager.mountAll(List.of(new ConfigurationPlugin(snapshot)));
            assertSame(snapshot, services.findSingleton(scope, ConfigSnapshot.class).orElseThrow());
        }
    }
}
