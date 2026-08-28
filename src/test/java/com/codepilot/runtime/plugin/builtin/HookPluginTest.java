package com.codepilot.runtime.plugin.builtin;

import com.codepilot.config.HookConfig;
import com.codepilot.hook.HookEngine;
import com.codepilot.runtime.plugin.PluginManager;
import com.codepilot.runtime.plugin.RuntimeEventBus;
import com.codepilot.runtime.plugin.ServiceRegistry;
import com.codepilot.runtime.plugin.ServiceScope;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HookPluginTest {
    @Test
    void buildsConfiguredEngineInsideThePluginAndPublishesItAsAService() throws Exception {
        var config = new HookConfig();
        config.setId("notice");
        config.setEvent("session_start");
        config.setType("prompt");
        config.setMessage("configured");
        var services = new ServiceRegistry();
        var scope = ServiceScope.global("test");
        var manager = new PluginManager(services, new RuntimeEventBus(), scope);
        try {
            manager.mountAll(List.of(new HookPlugin(List.of(config))));
            var engine = services.findSingleton(scope, HookEngine.class).orElseThrow();
            var results = engine.runHooks(new HookEngine.HookContext(
                    HookEngine.EventName.SESSION_START, null, null, null, null, null));
            assertEquals("configured", results.getFirst().output());
        } finally {
            manager.close();
        }
    }
}
