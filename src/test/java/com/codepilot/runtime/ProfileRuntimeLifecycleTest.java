package com.codepilot.runtime;

import com.codepilot.runtime.plugin.*;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class ProfileRuntimeLifecycleTest {
    @Test void facadeOwnsSessionStateAndClosesIdempotently() throws Exception {
        var services=new ServiceRegistry();
        var events=new RuntimeEventBus();
        var scope=ServiceScope.global("test");
        var plugins=new PluginManager(services,events,scope);
        var runtime=new ProfileRuntime(plugins,events,services,scope,null,null,null,ConfigSnapshot.defaults());
        var session=runtime.startSession("profile","agent");
        assertEquals("READY",session.state());
        assertEquals("RUNNING",runtime.submit(session.id(),"hello").state());
        assertEquals("CANCELLED",runtime.cancel(session.id(),"user").state());
        assertEquals(com.codepilot.runtime.spi.HealthSnapshot.Status.UP,
                runtime.health().get("runtime-event-bus").status());
        assertThrows(UnsupportedOperationException.class,
                () -> runtime.health().put("other", null));
        runtime.close();
        runtime.close();
        assertThrows(IllegalStateException.class,() -> runtime.status(session.id()));
    }

    @Test
    void closeReleasesDynamicPluginsBeforeStaticPluginsAndRejectsManagement() throws Exception {
        var services = new ServiceRegistry();
        var events = new RuntimeEventBus();
        var scope = ServiceScope.global("test");
        var plugins = new PluginManager(services, events, scope);
        var dynamicPlugins = new DynamicPluginManager(services, events, scope);
        var dynamicWasGoneWhenStaticClosed = new AtomicBoolean();
        CodePilotPlugin staticPlugin = plugin("static-observer", CapabilityManifest.empty(), context ->
                Registration.once(() -> dynamicWasGoneWhenStaticClosed.set(
                        services.findSingleton(scope, CloseMarker.class).isEmpty())));
        CodePilotPlugin dynamicPlugin = plugin("dynamic-marker", new CapabilityManifest(
                Set.of(new CapabilityOffer(CapabilityKey.of(CloseMarker.class), "1.0.0", true)), Set.of()),
                context -> context.registerSingleton(CloseMarker.class, new CloseMarker()));
        plugins.mountAll(java.util.List.of(staticPlugin), java.util.Map.of());
        dynamicPlugins.attach(dynamicPlugin, null);
        var runtime = new ProfileRuntime(plugins, dynamicPlugins, events, services, scope,
                null, null, null, ConfigSnapshot.defaults());

        runtime.close();

        assertTrue(dynamicWasGoneWhenStaticClosed.get());
        assertTrue(services.findSingleton(scope, CloseMarker.class).isEmpty());
        assertThrows(IllegalStateException.class, () -> dynamicPlugins.attach(dynamicPlugin, null));
        assertThrows(IllegalStateException.class,
                () -> dynamicPlugins.detach("dynamic-marker", DetachMode.CASCADE));
        assertThrows(IllegalStateException.class, () -> dynamicPlugins.retry("dynamic-marker"));
        assertThrows(IllegalStateException.class,
                () -> dynamicPlugins.replace("dynamic-marker", dynamicPlugin, null));
    }

    private static CodePilotPlugin plugin(String id, CapabilityManifest manifest, PluginMount mount) {
        return new CodePilotPlugin() {
            @Override public PluginDescriptor descriptor() {
                return PluginDescriptor.of(id, "1.0.0");
            }

            @Override public CapabilityManifest capabilities() {
                return manifest;
            }

            @Override public Registration mount(PluginContext context) throws Exception {
                return mount.mount(context);
            }
        };
    }

    private static final class CloseMarker { }

    @FunctionalInterface
    private interface PluginMount {
        Registration mount(PluginContext context) throws Exception;
    }
}
