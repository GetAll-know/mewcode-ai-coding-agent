package com.mewcode.runtime.plugin.builtin;

import com.mewcode.evolution.SkillEvolutionConfig;
import com.mewcode.runtime.ConfigSnapshot;
import com.mewcode.runtime.plugin.PluginManager;
import com.mewcode.runtime.plugin.RuntimeEventBus;
import com.mewcode.runtime.plugin.ServiceRegistry;
import com.mewcode.runtime.plugin.ServiceScope;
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
