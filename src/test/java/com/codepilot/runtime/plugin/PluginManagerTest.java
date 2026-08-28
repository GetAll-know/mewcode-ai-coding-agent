package com.codepilot.runtime.plugin;

import com.codepilot.runtime.plugin.builtin.LegacyComponentsPlugin;
import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolCategory;
import com.codepilot.tool.ToolRegistry;
import com.codepilot.tool.ToolResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginManagerTest {

    @Test
    void mountsDependenciesTopologicallyAndStopsInReverseOrder() throws Exception {
        List<String> order = new ArrayList<>();
        CodePilotPlugin base = plugin("base", Set.of(), Set.of(), context -> {
            order.add("mount-base");
            return Registration.once(() -> order.add("stop-base"));
        });
        CodePilotPlugin optional = plugin("optional", Set.of(), Set.of(), context -> {
            order.add("mount-optional");
            return Registration.once(() -> order.add("stop-optional"));
        });
        CodePilotPlugin feature = plugin("feature", Set.of("base"), Set.of("optional"), context -> {
            order.add("mount-feature");
            return Registration.once(() -> order.add("stop-feature"));
        });
        PluginManager manager = manager();

        manager.mountAll(List.of(feature, optional, base));
        assertEquals(List.of("base", "optional", "feature"), manager.activePluginIds());
        manager.close();

        assertEquals(List.of("mount-base", "mount-optional", "mount-feature",
                "stop-feature", "stop-optional", "stop-base"), order);
        assertTrue(manager.statuses().values().stream()
                .allMatch(status -> status.state() == PluginState.STOPPED));
    }

    @Test
    void mountsCapabilityProviderBeforeConsumerWithoutPluginIdDependency() throws Exception {
        List<String> order = new ArrayList<>();
        CapabilityKey text = CapabilityKey.of(String.class);
        CodePilotPlugin provider = capabilityPlugin("text-provider",
                new CapabilityManifest(Set.of(
                        new CapabilityOffer(text, "1.2.0", true)), Set.of()), context -> {
                    order.add("provider");
                    return context.registerSingleton(String.class, "ready");
                });
        CodePilotPlugin consumer = capabilityPlugin("text-consumer",
                new CapabilityManifest(Set.of(), Set.of(new CapabilityRequirement(
                        text, ">=1.0.0", RequirementKind.REQUIRED,
                        SelectionPolicy.HIGHEST_COMPATIBLE_VERSION))), context -> {
                    assertEquals("ready", context.findSingleton(String.class).orElseThrow());
                    order.add("consumer");
                    return Registration.noop();
                });
        PluginManager manager = manager();

        manager.mountAll(List.of(consumer, provider));

        assertEquals(List.of("text-provider", "text-consumer"), manager.activePluginIds());
        assertEquals(List.of("provider", "consumer"), order);
        manager.close();
    }

    @Test
    void capabilityDependencyFailsBeforeMountWhenMissingIncompatibleOrAmbiguous() {
        CapabilityKey text = CapabilityKey.of(String.class);
        AtomicInteger mounts = new AtomicInteger();
        CodePilotPlugin consumer = capabilityPlugin("consumer",
                new CapabilityManifest(Set.of(), Set.of(new CapabilityRequirement(
                        text, ">=2.0.0", RequirementKind.REQUIRED,
                        SelectionPolicy.HIGHEST_COMPATIBLE_VERSION))), context -> {
                    mounts.incrementAndGet();
                    return Registration.noop();
                });

        PluginLoadException missing = assertThrows(PluginLoadException.class,
                () -> manager().mountAll(List.of(consumer)));
        assertTrue(missing.getMessage().contains("missing required capability"));

        CodePilotPlugin oldProvider = capabilityPlugin("old-provider",
                new CapabilityManifest(Set.of(
                        new CapabilityOffer(text, "1.0.0", false)), Set.of()),
                context -> context.registerSingleton(String.class, "old"));
        PluginLoadException incompatible = assertThrows(PluginLoadException.class,
                () -> manager().mountAll(List.of(consumer, oldProvider)));
        assertTrue(incompatible.getMessage().contains("version not satisfied"));

        CodePilotPlugin first = capabilityPlugin("first-provider",
                new CapabilityManifest(Set.of(
                        new CapabilityOffer(text, "2.0.0", false)), Set.of()),
                context -> Registration.noop());
        CodePilotPlugin second = capabilityPlugin("second-provider",
                new CapabilityManifest(Set.of(
                        new CapabilityOffer(text, "2.0.0", false)), Set.of()),
                context -> Registration.noop());
        PluginLoadException ambiguous = assertThrows(PluginLoadException.class,
                () -> manager().mountAll(List.of(consumer, first, second)));
        assertTrue(ambiguous.getMessage().contains("ambiguous required capability"));
        assertEquals(0, mounts.get());
    }

    @Test
    void reportsMissingDependencyAndCycle() {
        PluginManager missingManager = manager();
        PluginLoadException missing = assertThrows(PluginLoadException.class,
                () -> missingManager.mountAll(List.of(plugin(
                        "feature", Set.of("missing"), Set.of(), context -> Registration.noop()))));
        assertTrue(missing.getMessage().contains("missing"));
        assertEquals(PluginState.FAILED,
                missingManager.statuses().get("feature").state());

        PluginManager cycleManager = manager();
        CodePilotPlugin a = plugin("a", Set.of("b"), Set.of(), context -> Registration.noop());
        CodePilotPlugin b = plugin("b", Set.of("a"), Set.of(), context -> Registration.noop());
        PluginLoadException cycle = assertThrows(PluginLoadException.class,
                () -> cycleManager.mountAll(List.of(a, b)));
        assertTrue(cycle.getMessage().contains("cycle"));
        assertEquals(PluginState.FAILED, cycleManager.statuses().get("a").state());
        assertEquals(PluginState.FAILED, cycleManager.statuses().get("b").state());
    }

    @Test
    void duplicatePluginIdReportsBothImplementationSources() {
        CodePilotPlugin first = plugin("duplicate", Set.of(), Set.of(), context -> Registration.noop());
        CodePilotPlugin second = plugin("duplicate", Set.of(), Set.of(), context -> Registration.noop());

        PluginLoadException failure = assertThrows(PluginLoadException.class,
                () -> manager().mountAll(List.of(first, second)));

        assertTrue(failure.getMessage().contains("duplicate plugin id 'duplicate'"));
        assertTrue(failure.getMessage().contains("from sources '"));
        assertTrue(failure.getMessage().contains("' and '"));
    }

    @Test
    void rejectsIncompatibleDependencyVersionWithDependencyChain() {
        CodePilotPlugin base = plugin("base", Set.of(), Set.of(), context -> Registration.noop());
        CodePilotPlugin feature = plugin("feature", Set.of("base@>=2.0.0"), Set.of(),
                context -> Registration.noop());

        PluginLoadException failure = assertThrows(PluginLoadException.class,
                () -> manager().mountAll(List.of(feature, base)));

        assertTrue(failure.getMessage().contains("plugin 'feature' -> dependency 'base'"));
        assertTrue(failure.getMessage().contains("requires >=2.0.0 but found 1.0.0"));
    }

    @Test
    void mountFailureRollsBackPartialContextAndEarlierPluginsInReverse() {
        List<String> order = new ArrayList<>();
        ServiceRegistry services = new ServiceRegistry();
        RuntimeEventBus events = new RuntimeEventBus();
        ServiceScope scope = ServiceScope.global("global");
        PluginManager manager = new PluginManager(services, events, scope);
        CodePilotPlugin base = plugin("base", Set.of(), Set.of(), context -> {
            context.registerSingleton(String.class, "base-service");
            return Registration.once(() -> order.add("stop-base"));
        });
        CodePilotPlugin failing = plugin("failing", Set.of("base"), Set.of(), context -> {
            context.subscribe(String.class, ignored -> { });
            context.registerSingleton(Integer.class, 1);
            throw new IllegalStateException("mount exploded");
        });

        PluginLoadException failure = assertThrows(PluginLoadException.class,
                () -> manager.mountAll(List.of(failing, base)));

        assertTrue(failure.getCause().getMessage().contains("mount exploded"));
        assertEquals(List.of("stop-base"), order);
        assertTrue(services.findSingleton(scope, String.class).isEmpty());
        assertTrue(services.findSingleton(scope, Integer.class).isEmpty());
        assertEquals(0, services.layerCount());
        assertEquals(0, events.listenerCount());
        assertEquals(PluginState.STOPPED, manager.statuses().get("base").state());
        assertEquals(PluginState.FAILED, manager.statuses().get("failing").state());
    }

    @Test
    void unloadRemovesLegacyServicesAndListenersWithoutChangingComponentIdentity() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        RuntimeEventBus events = new RuntimeEventBus();
        ServiceScope scope = ServiceScope.global("global");
        ToolRegistry tools = new ToolRegistry();
        tools.register(tool("Probe"));
        AtomicInteger observed = new AtomicInteger();
        CodePilotPlugin listener = plugin("listener", Set.of("legacy-components"), Set.of(), context -> {
            context.subscribe(String.class, ignored -> observed.incrementAndGet());
            return Registration.noop();
        });
        PluginManager manager = new PluginManager(services, events, scope);

        manager.mountAll(List.of(listener, new LegacyComponentsPlugin(tools, null, null)));
        assertEquals(tools, services.findSingleton(scope, ToolRegistry.class).orElseThrow());
        assertTrue(services.findProvider(scope, Tool.class, "Probe").isPresent());
        events.publish("before-close");
        assertEquals(1, observed.get());

        manager.close();
        assertTrue(services.findSingleton(scope, ToolRegistry.class).isEmpty());
        assertTrue(services.findProvider(scope, Tool.class, "Probe").isEmpty());
        assertEquals(0, events.listenerCount());
        events.publish("after-close");
        assertEquals(1, observed.get());
    }

    @Test
    void concurrentManagerCloseWaitsForAndReleasesPluginExactlyOnce() throws Exception {
        AtomicInteger releases = new AtomicInteger();
        CountDownLatch releaseStarted = new CountDownLatch(1);
        CountDownLatch allowRelease = new CountDownLatch(1);
        CodePilotPlugin plugin = plugin("background", Set.of(), Set.of(), context ->
                Registration.once(() -> {
                    releaseStarted.countDown();
                    assertTrue(allowRelease.await(2, TimeUnit.SECONDS));
                    releases.incrementAndGet();
                }));
        PluginManager manager = manager();
        manager.mountAll(List.of(plugin));
        var failures = Collections.synchronizedList(new ArrayList<Throwable>());

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 8; index++) {
                executor.submit(() -> {
                    try {
                        manager.close();
                    } catch (Throwable failure) {
                        failures.add(failure);
                    }
                });
            }
            assertTrue(releaseStarted.await(2, TimeUnit.SECONDS));
            assertEquals(0, releases.get());
            allowRelease.countDown();
        }

        assertTrue(failures.isEmpty());
        assertEquals(1, releases.get());
        assertEquals(PluginState.STOPPED, manager.statuses().get("background").state());
    }

    @Test
    void startupBatchUsesDynamicDirectoryAndCloseWaitsForCapabilityLease() throws Exception {
        CapabilityKey text = CapabilityKey.of(String.class);
        CodePilotPlugin provider = capabilityPlugin("startup-provider",
                new CapabilityManifest(Set.of(new CapabilityOffer(text, "1.0.0", true)),
                        Set.of()),
                context -> context.registerSingleton(String.class, "ready"));
        PluginManager manager = manager();
        manager.mountAll(List.of(provider));

        DynamicPluginStatus status = manager.dynamicPlugins().snapshot().plugins()
                .get("startup-provider");
        assertEquals(DynamicPluginState.ACTIVE, status.state());
        assertEquals(DynamicPluginSource.STATIC_RUNTIME, status.source());
        CapabilityLease<String> lease = manager.dynamicPlugins().<String>ref(text).acquire();

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var closing = executor.submit(() -> {
                manager.close();
                return null;
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (manager.dynamicPlugins().snapshot().plugins().get("startup-provider").state()
                    != DynamicPluginState.QUIESCING && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            assertFalse(closing.isDone());
            lease.close();
            closing.get(2, TimeUnit.SECONDS);
        }

        assertTrue(manager.dynamicPlugins().snapshot().plugins().isEmpty());
    }

    @Test
    void closeAggregatesMultipleFailuresWithoutHidingFirstCause() throws Exception {
        CodePilotPlugin first = plugin("first", Set.of(), Set.of(), context ->
                Registration.once(() -> { throw new IllegalStateException("first-close"); }));
        CodePilotPlugin second = plugin("second", Set.of("first"), Set.of(), context ->
                Registration.once(() -> { throw new IllegalArgumentException("second-close"); }));
        PluginManager manager = manager();
        manager.mountAll(List.of(second, first));

        Exception failure = assertThrows(Exception.class, manager::close);

        assertEquals("second-close", failure.getMessage());
        assertEquals(1, failure.getSuppressed().length);
        assertEquals("first-close", failure.getSuppressed()[0].getMessage());
        manager.close();
    }

    @Test
    void discoversAndMountsTrustedServiceLoaderPluginAlongsideBuiltins() throws Exception {
        CodePilotPlugin builtin = plugin(
                "builtin", Set.of(), Set.of(), context -> Registration.noop());

        List<CodePilotPlugin> discovered = PluginManager.discover(
                List.of(builtin), getClass().getClassLoader());

        assertEquals("builtin", discovered.getFirst().descriptor().id());
        assertTrue(discovered.stream().anyMatch(plugin ->
                plugin.descriptor().id().equals("service-loaded-test")));
        PluginManager manager = manager();
        manager.mountAll(discovered);
        assertEquals(DynamicPluginSource.STATIC_RUNTIME,
                manager.dynamicPlugins().snapshot().plugins().get("service-loaded-test").source());
        manager.close();
    }

    @Test
    void profileManagerMountsGlobalPluginsAtParentAndRejectsNarrowerDependencies() throws Exception {
        var global = ServiceScope.global("global-parent");
        var profile = global.child("profile-a", ScopeType.PROFILE);
        var services = new ServiceRegistry();
        var manager = new PluginManager(services, new RuntimeEventBus(), profile);
        CodePilotPlugin globalPlugin = plugin("global-service", Set.of(), Set.of(), context ->
                context.registerSingleton(String.class, "global"));
        manager.mountAll(List.of(globalPlugin));
        assertEquals("global", services.findSingleton(global, String.class).orElseThrow());
        assertEquals("global", services.findSingleton(profile, String.class).orElseThrow());
        manager.close();

        CodePilotPlugin profileProvider = new CodePilotPlugin() {
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("profile-provider", "1", Set.of(), Set.of(),
                        Set.of(ScopeType.PROFILE), Void.class);
            }
            public Registration mount(PluginContext context) { return Registration.noop(); }
        };
        CodePilotPlugin invalidGlobalConsumer = plugin("global-consumer",
                Set.of("profile-provider"), Set.of(), context -> Registration.noop());
        var invalid = new PluginManager(new ServiceRegistry(), new RuntimeEventBus(), profile);
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> invalid.mountAll(List.of(invalidGlobalConsumer, profileProvider)));
        assertTrue(failure.getMessage().contains("cannot depend on narrower plugin"));
    }

    @Test
    void descriptorIsResolvedOnceAndReusedAcrossGraphMountAndClose() throws Exception {
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        CodePilotPlugin counted = new CodePilotPlugin() {
            public PluginDescriptor descriptor() {
                reads.incrementAndGet();
                return new PluginDescriptor("counted", "1.0.0", Set.of("dependency@>=1.0.0"),
                        Set.of(), Set.of(ScopeType.GLOBAL), Void.class);
            }
            public Registration mount(PluginContext context) { return Registration.noop(); }
        };
        var manager = manager();
        manager.mountAll(List.of(counted, plugin("dependency", Set.of(), Set.of(),
                context -> Registration.noop())));
        assertEquals(List.of("dependency", "counted"), manager.activePluginIds());
        manager.close();
        assertEquals(1, reads.get());
    }

    private static PluginManager manager() {
        return new PluginManager(new ServiceRegistry(), new RuntimeEventBus(),
                ServiceScope.global("global"));
    }

    private static Tool tool(String name) {
        return new Tool() {
            public String name() { return name; }
            public String description() { return "test tool"; }
            public ToolCategory category() { return ToolCategory.READ; }
            public Map<String, Object> schema() {
                return Map.of("name", name, "description", description(),
                        "input_schema", Map.of("type", "object"));
            }
            public ToolResult execute(Map<String, Object> args) {
                return ToolResult.success("ok");
            }
        };
    }

    private static CodePilotPlugin plugin(String id, Set<String> requires, Set<String> optional,
                                        MountAction action) {
        return new CodePilotPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "1.0.0", requires, optional,
                        Set.of(ScopeType.GLOBAL), Void.class);
            }

            @Override
            public Registration mount(PluginContext context) throws Exception {
                return action.mount(context);
            }
        };
    }

    private static CodePilotPlugin capabilityPlugin(String id, CapabilityManifest manifest,
                                                  MountAction action) {
        return new CodePilotPlugin() {
            @Override public PluginDescriptor descriptor() {
                return PluginDescriptor.of(id, "1.0.0");
            }

            @Override public CapabilityManifest capabilities() {
                return manifest;
            }

            @Override public Registration mount(PluginContext context) throws Exception {
                return action.mount(context);
            }
        };
    }

    @FunctionalInterface
    private interface MountAction {
        Registration mount(PluginContext context) throws Exception;
    }
}
