package com.codepilot.runtime.plugin;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DynamicPluginManagerTest {

    private static final CapabilityKey CLOCK = new CapabilityKey(Runnable.class, "clock");

    @Test
    void providerArrivalActivatesWaitingConsumerAndRemovalReactivatesIt() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        RuntimeEventBus events = new RuntimeEventBus();
        DynamicPluginManager manager = new DynamicPluginManager(
                services, events, ServiceScope.global("global"));
        AtomicInteger consumerMounts = new AtomicInteger();
        AtomicInteger consumerStops = new AtomicInteger();

        CodePilotPlugin consumer = plugin("consumer", new CapabilityManifest(Set.of(),
                Set.of(CapabilityRequirement.required(CLOCK))), context -> {
            assertTrue(context.findProvider(Runnable.class, "clock").isPresent());
            consumerMounts.incrementAndGet();
            return Registration.once(consumerStops::incrementAndGet);
        });
        CodePilotPlugin provider = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()), context ->
                context.registerProvider(Runnable.class, "clock", () -> { }));

        DynamicPluginStatus waiting = manager.attach(consumer, null);
        assertEquals(DynamicPluginState.WAITING, waiting.state());
        assertEquals(DynamicPluginReasonCode.MISSING_CAPABILITY, waiting.reasonCode());
        assertEquals(DynamicPluginTrigger.ATTACH, waiting.trigger());
        assertEquals(CapabilityBindingState.MISSING, waiting.bindings().getFirst().state());
        assertEquals(DynamicPluginState.ACTIVE, manager.attach(provider, null).state());
        assertEquals(List.of("consumer", "provider"), manager.activePluginIds());
        assertEquals(1, consumerMounts.get());
        assertEquals(DynamicPluginTrigger.DEPENDENCY_CHANGE,
                manager.statuses().get("consumer").trigger());
        CapabilityBinding binding = manager.statuses().get("consumer").bindings().getFirst();
        assertEquals(CapabilityBindingState.BOUND, binding.state());
        assertEquals("provider", binding.providers().getFirst().pluginId());

        assertEquals(DynamicPluginState.REMOVED,
                manager.detach("provider", DetachMode.CASCADE).state());
        assertEquals(DynamicPluginState.WAITING, manager.statuses().get("consumer").state());
        assertEquals(CapabilityBindingState.MISSING,
                manager.statuses().get("consumer").bindings().getFirst().state());
        assertEquals(1, consumerStops.get());

        CodePilotPlugin replacement = plugin("replacement", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "2.0.0", true)), Set.of()), context ->
                context.registerProvider(Runnable.class, "clock", () -> { }));
        assertEquals(DynamicPluginState.ACTIVE, manager.attach(replacement, null).state());
        assertEquals(DynamicPluginState.ACTIVE, manager.statuses().get("consumer").state());
        assertEquals(2, consumerMounts.get());
        manager.close();
        assertEquals(2, consumerStops.get());
    }

    @Test
    void rejectModeProtectsActiveConsumers() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        DynamicPluginManager manager = new DynamicPluginManager(
                services, new RuntimeEventBus(), ServiceScope.global("global"));
        CodePilotPlugin provider = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()), context ->
                context.registerProvider(Runnable.class, "clock", () -> { }));
        CodePilotPlugin consumer = plugin("consumer", new CapabilityManifest(Set.of(),
                Set.of(CapabilityRequirement.required(CLOCK))), context -> Registration.noop());
        manager.attach(provider, null);
        manager.attach(consumer, null);

        Exception failure = org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                () -> manager.detach("provider", DetachMode.REJECT_IF_REQUIRED));
        assertTrue(failure.getMessage().contains("consumer"));
        assertEquals(DynamicPluginState.ACTIVE, manager.statuses().get("provider").state());
        manager.close();
    }

    @Test
    void rejectModeAllowsSafeDetachWhenCompatibleAlternativeExists() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        CapabilityKey lowKey = new CapabilityKey(Runnable.class, "low");
        CapabilityKey highKey = new CapabilityKey(Runnable.class, "high");
        CodePilotPlugin low = plugin("low", new CapabilityManifest(
                Set.of(new CapabilityOffer(lowKey, "1.0.0", false)), Set.of()), context ->
                context.registerProvider(Runnable.class, "low", () -> { }));
        CodePilotPlugin high = plugin("high", new CapabilityManifest(
                Set.of(new CapabilityOffer(highKey, "2.0.0", false)), Set.of()), context ->
                context.registerProvider(Runnable.class, "high", () -> { }));
        CapabilityRequirement requirement = new CapabilityRequirement(
                new CapabilityKey(Runnable.class, ""), ">=1.0.0",
                RequirementKind.REQUIRED, SelectionPolicy.HIGHEST_COMPATIBLE_VERSION);
        AtomicInteger mounts = new AtomicInteger();
        AtomicInteger stops = new AtomicInteger();
        CodePilotPlugin consumer = plugin("consumer", new CapabilityManifest(
                Set.of(), Set.of(requirement)), context -> {
            mounts.incrementAndGet();
            return Registration.once(stops::incrementAndGet);
        });
        manager.attach(low, null);
        manager.attach(high, null);
        manager.attach(consumer, null);
        assertEquals("high", manager.statuses().get("consumer")
                .bindings().getFirst().providers().getFirst().pluginId());

        assertEquals(DynamicPluginState.REMOVED,
                manager.detach("high", DetachMode.REJECT_IF_REQUIRED).state());
        assertEquals(DynamicPluginState.ACTIVE, manager.statuses().get("consumer").state());
        assertEquals("low", manager.statuses().get("consumer")
                .bindings().getFirst().providers().getFirst().pluginId());
        assertEquals(2, mounts.get());
        assertEquals(1, stops.get());
        manager.close();
    }

    @Test
    void cascadeDetachStopsConsumersBeforeTheirProvider() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        List<String> stopped = new ArrayList<>();
        CapabilityKey base = new CapabilityKey(Runnable.class, "base");
        CapabilityKey derived = new CapabilityKey(Runnable.class, "derived");
        manager.attach(plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(base, "1.0.0", true)), Set.of()), context ->
                context.registerProvider(Runnable.class, "base", () -> { })), null);
        manager.attach(plugin("consumer", new CapabilityManifest(
                Set.of(new CapabilityOffer(derived, "1.0.0", true)),
                Set.of(CapabilityRequirement.required(base))), context -> {
                    context.registerProvider(Runnable.class, "derived", () -> { });
                    return Registration.once(() -> stopped.add("consumer"));
                }), null);
        manager.attach(plugin("grand-consumer", new CapabilityManifest(Set.of(),
                Set.of(CapabilityRequirement.required(derived))),
                context -> Registration.once(() -> stopped.add("grand-consumer"))), null);
        assertEquals(DynamicPluginState.REMOVED,
                manager.detach("provider", DetachMode.CASCADE).state());
        assertEquals(List.of("grand-consumer", "consumer"), stopped);
        manager.close();
    }

    @Test
    void staticConsumerBlocksCascadeDetachAndReplacementOfItsProvider() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        ServiceScope scope = ServiceScope.global("global");
        DynamicPluginManager manager = new DynamicPluginManager(
                services, new RuntimeEventBus(), scope);
        CapabilityKey text = CapabilityKey.of(String.class);
        CodePilotPlugin provider = plugin("dynamic-provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(text, "1.0.0", true)), Set.of()),
                context -> context.registerSingleton(String.class, "original"));
        CodePilotPlugin staticConsumer = plugin("static-consumer", new CapabilityManifest(
                Set.of(), Set.of(CapabilityRequirement.required(text))),
                context -> Registration.noop());
        manager.attach(provider, null);
        manager.adoptStatic(staticConsumer);

        Exception detachFailure = assertThrows(Exception.class,
                () -> manager.detach("dynamic-provider", DetachMode.CASCADE));
        assertTrue(detachFailure.getMessage().contains("static-consumer"));

        CodePilotPlugin replacement = plugin("dynamic-provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(text, "2.0.0", true)), Set.of()),
                context -> context.registerSingleton(String.class, "replacement"));
        Exception replaceFailure = assertThrows(Exception.class,
                () -> manager.replace("dynamic-provider", replacement, null));
        assertTrue(replaceFailure.getMessage().contains("static-consumer"));
        assertEquals(DynamicPluginState.ACTIVE,
                manager.statuses().get("dynamic-provider").state());
        assertEquals("original", services.findSingleton(scope, String.class).orElseThrow());
        manager.close();
    }

    @Test
    void capabilityLeaseBlocksProviderRemovalUntilReleased() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        CodePilotPlugin provider = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()), context ->
                context.registerProvider(Runnable.class, "clock", () -> { }));
        manager.attach(provider, null);
        CapabilityLease<Runnable> lease = manager.<Runnable>ref(CLOCK).acquire();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertEquals(1, manager.statuses().get("provider").inFlight());
            assertTrue(manager.statuses().get("provider").activationGeneration() > 0);
            var removal = executor.submit(() -> manager.detach("provider", DetachMode.CASCADE));
            Thread.sleep(50);
            assertTrue(!removal.isDone());
            IllegalStateException unavailable = assertThrows(IllegalStateException.class,
                    () -> manager.<Runnable>ref(CLOCK).acquire());
            assertTrue(unavailable.getMessage().contains("unavailable"));
            lease.close();
            assertEquals(DynamicPluginState.REMOVED, removal.get(2, TimeUnit.SECONDS).state());
        }
        manager.close();
    }

    @Test
    void leaseOwnerCannotSynchronouslyWaitForItsOwnProviderRemoval() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        CodePilotPlugin provider = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()), context ->
                context.registerProvider(Runnable.class, "clock", () -> { }));
        manager.attach(provider, null);
        try (CapabilityLease<Runnable> ignored = manager.<Runnable>ref(CLOCK).acquire()) {
            Exception failure = assertThrows(Exception.class,
                    () -> manager.detach("provider", DetachMode.CASCADE));
            assertTrue(failure.getMessage().contains("caller holds a lease"));
        }
        manager.close();
    }

    @Test
    void failedStagedActivationDoesNotPublishServices() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        DynamicPluginManager manager = new DynamicPluginManager(
                services, new RuntimeEventBus(), ServiceScope.global("global"));
        CodePilotPlugin failing = plugin("failing", new CapabilityManifest(Set.of(), Set.of()), context -> {
            context.registerSingleton(String.class, "not-visible");
            throw new IllegalStateException("activation failed");
        });

        assertThrows(Exception.class, () -> manager.attach(failing, null));
        assertTrue(services.findSingleton(ServiceScope.global("global"), String.class).isEmpty());
        manager.close();
    }

    @Test
    void activationValidationFailureClosesPluginOwnedRegistration() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        AtomicInteger closes = new AtomicInteger();
        CodePilotPlugin invalid = plugin("invalid-owned-resource", new CapabilityManifest(
                Set.of(new CapabilityOffer(CapabilityKey.of(String.class), "1.0.0", true)), Set.of()),
                context -> Registration.once(closes::incrementAndGet));

        assertThrows(Exception.class, () -> manager.attach(invalid, null));
        assertEquals(1, closes.get());
        assertTrue(manager.statuses().isEmpty());

        manager.close();
    }

    @Test
    void cleanupFailureBlocksReuseUntilExplicitForceIsolation() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        CodePilotPlugin failingClose = plugin("cleanup-failure", CapabilityManifest.empty(),
                context -> () -> { throw new IllegalStateException("close failed"); });
        CodePilotPlugin replacement = plugin("cleanup-failure", CapabilityManifest.empty(),
                context -> Registration.noop());
        manager.attach(failingClose, null);

        assertThrows(Exception.class,
                () -> manager.detach("cleanup-failure", DetachMode.CASCADE));
        DynamicPluginStatus failed = manager.statuses().get("cleanup-failure");
        assertEquals(DynamicPluginState.FAILED, failed.state());
        assertEquals(DynamicPluginReasonCode.CLEANUP_FAILED, failed.reasonCode());
        assertEquals("IllegalStateException", failed.failureType());
        assertThrows(PluginLoadException.class, () -> manager.retry("cleanup-failure"));
        assertThrows(PluginLoadException.class,
                () -> manager.detach("cleanup-failure", DetachMode.CASCADE));
        assertThrows(PluginLoadException.class,
                () -> manager.replace("cleanup-failure", replacement, null));
        assertThrows(PluginLoadException.class,
                () -> manager.attach(replacement, null));

        DynamicPluginStatus isolated = manager.detach(
                "cleanup-failure", DetachMode.FORCE_ISOLATE);
        assertEquals(DynamicPluginState.REMOVED, isolated.state());
        assertEquals(DynamicPluginReasonCode.FORCED_ISOLATION, isolated.reasonCode());
        assertEquals(DynamicPluginTrigger.FORCE_ISOLATION, isolated.trigger());
        assertEquals(DynamicPluginState.ACTIVE, manager.attach(replacement, null).state());

        manager.close();
    }

    @Test
    void activationCleanupFailureRemainsDiagnosableUntilForceIsolation() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        CodePilotPlugin invalid = plugin("activation-cleanup-failure", new CapabilityManifest(
                Set.of(new CapabilityOffer(CapabilityKey.of(String.class), "1.0.0", true)), Set.of()),
                context -> () -> { throw new IllegalStateException("activation cleanup failed"); });

        assertThrows(Exception.class, () -> manager.attach(invalid, null));
        DynamicPluginStatus failed = manager.statuses().get("activation-cleanup-failure");
        assertEquals(DynamicPluginState.FAILED, failed.state());
        assertEquals(DynamicPluginReasonCode.CLEANUP_FAILED, failed.reasonCode());
        assertThrows(PluginLoadException.class,
                () -> manager.retry("activation-cleanup-failure"));
        assertEquals(DynamicPluginState.REMOVED, manager.detach(
                "activation-cleanup-failure", DetachMode.FORCE_ISOLATE).state());

        manager.close();
    }

    @Test
    void stagedCommitFailureRollsBackEarlierServicesWithoutRemovingExistingService() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        ServiceScope scope = ServiceScope.global("global");
        Registration existing = services.registerSingleton(scope, Integer.class, 7);
        DynamicPluginManager manager = new DynamicPluginManager(
                services, new RuntimeEventBus(), scope);
        CodePilotPlugin plugin = plugin("commit-failure", new CapabilityManifest(Set.of(
                new CapabilityOffer(CapabilityKey.of(String.class), "1.0.0", true),
                new CapabilityOffer(CapabilityKey.of(Integer.class), "1.0.0", true)), Set.of()), context -> {
            context.registerSingleton(String.class, "temporary");
            context.registerSingleton(Integer.class, 9);
            return Registration.noop();
        });

        try {
            assertThrows(Exception.class, () -> manager.attach(plugin, null));
            assertTrue(services.findSingleton(scope, String.class).isEmpty());
            assertEquals(7, services.findSingleton(scope, Integer.class).orElseThrow());
        } finally {
            manager.close();
            existing.close();
        }
    }

    @Test
    void failingLifecycleListenerDoesNotBreakCommittedPluginState() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        ServiceScope scope = ServiceScope.global("global");
        RuntimeEventBus events = new RuntimeEventBus();
        DynamicPluginManager manager = new DynamicPluginManager(services, events, scope);
        events.subscribe(DynamicPluginManager.DynamicPluginLifecycleEvent.class, event -> {
            if (event.state() == DynamicPluginState.ACTIVE) {
                throw new IllegalStateException("listener failure");
            }
        });
        CodePilotPlugin plugin = plugin("event-provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CapabilityKey.of(String.class), "1.0.0", true)), Set.of()),
                context -> context.registerSingleton(String.class, "available"));

        assertEquals(DynamicPluginState.ACTIVE, manager.attach(plugin, null).state());
        assertEquals("available", services.findSingleton(scope, String.class).orElseThrow());
        assertEquals(1, events.health().deliveryFailures());

        manager.close();
    }

    @Test
    void lifecycleListenerManagementIsQueuedUntilTheCurrentOperationCompletes() throws Exception {
        RuntimeEventBus events = new RuntimeEventBus();
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), events, ServiceScope.global("global"));
        AtomicBoolean inListener = new AtomicBoolean();
        AtomicReference<DynamicPluginStatus> queuedResult = new AtomicReference<>();
        CodePilotPlugin child = plugin("queued-child", CapabilityManifest.empty(), context -> {
            assertFalse(inListener.get());
            return Registration.noop();
        });
        events.subscribe(DynamicPluginManager.DynamicPluginLifecycleEvent.class, event -> {
            if (!event.pluginId().equals("root")
                    || event.state() != DynamicPluginState.DISCOVERED) return;
            inListener.set(true);
            try {
                queuedResult.set(manager.attach(child, null));
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            } finally {
                inListener.set(false);
            }
        });

        DynamicPluginStatus root = manager.attach(
                plugin("root", CapabilityManifest.empty(), context -> Registration.noop()), null);

        assertEquals(DynamicPluginState.ACTIVE, root.state());
        assertEquals(DynamicPluginState.DISCOVERED, queuedResult.get().state());
        assertEquals(DynamicPluginState.ACTIVE, manager.statuses().get("root").state());
        assertEquals(DynamicPluginState.ACTIVE, manager.statuses().get("queued-child").state());
        assertEquals(1, manager.metrics().queuedManagementOperations());
        assertEquals(0, manager.metrics().queuedManagementFailures());
        assertEquals(0, events.health().deliveryFailures());
        manager.close();
    }

    @Test
    void repeatedQueuedManagementRequestIsCoalescedBeforeExecution() throws Exception {
        RuntimeEventBus events = new RuntimeEventBus();
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), events, ServiceScope.global("global"));
        AtomicInteger mounts = new AtomicInteger();
        CodePilotPlugin child = plugin("coalesced-child", CapabilityManifest.empty(), context -> {
            mounts.incrementAndGet();
            return Registration.noop();
        });
        events.subscribe(DynamicPluginManager.DynamicPluginLifecycleEvent.class, event -> {
            if (!event.pluginId().equals("coalescing-root")
                    || event.state() != DynamicPluginState.DISCOVERED) return;
            try {
                manager.attach("same-request", child, null);
                manager.attach("same-request", child, null);
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });

        manager.attach(plugin("coalescing-root", CapabilityManifest.empty(),
                context -> Registration.noop()), null);

        assertEquals(1, mounts.get());
        assertEquals(1, manager.metrics().queuedManagementOperations());
        assertEquals(DynamicPluginState.ACTIVE,
                manager.statuses().get("coalesced-child").state());
        manager.close();
    }

    @Test
    void queuedManagementFailureIsIsolatedAndPublishesOnlyFailureType() throws Exception {
        RuntimeEventBus events = new RuntimeEventBus();
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), events, ServiceScope.global("global"));
        List<DynamicPluginManager.DynamicQueuedManagementEvent> results = new ArrayList<>();
        events.subscribe(DynamicPluginManager.DynamicQueuedManagementEvent.class, results::add);
        CodePilotPlugin failing = plugin("queued-failure", CapabilityManifest.empty(), context -> {
            throw new IllegalStateException("secret-token-value");
        });
        events.subscribe(DynamicPluginManager.DynamicPluginLifecycleEvent.class, event -> {
            if (!event.pluginId().equals("stable-root")
                    || event.state() != DynamicPluginState.DISCOVERED) return;
            try {
                manager.attach(failing, null);
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });

        manager.attach(plugin("stable-root", CapabilityManifest.empty(),
                context -> Registration.noop()), null);

        assertEquals(DynamicPluginState.ACTIVE,
                manager.statuses().get("stable-root").state());
        assertFalse(manager.statuses().containsKey("queued-failure"));
        assertEquals(1, results.size());
        assertFalse(results.getFirst().success());
        assertFalse(results.getFirst().failureType().isBlank());
        assertFalse(results.getFirst().failureType().contains("secret-token-value"));
        assertEquals(1, manager.metrics().queuedManagementFailures());
        assertEquals(0, events.health().deliveryFailures());
        manager.close();
    }

    @Test
    void unrelatedActivationFailureDoesNotRollbackExistingActivePlugin() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        ServiceScope scope = ServiceScope.global("global");
        DynamicPluginManager manager = new DynamicPluginManager(
                services, new RuntimeEventBus(), scope);
        CapabilityKey stableKey = CapabilityKey.of(String.class);
        CodePilotPlugin stable = plugin("stable", new CapabilityManifest(
                Set.of(new CapabilityOffer(stableKey, "1.0.0", true)), Set.of()),
                context -> context.registerSingleton(String.class, "still-active"));
        manager.attach(stable, null);
        long stableGeneration = manager.statuses().get("stable").activationGeneration();
        CodePilotPlugin failing = plugin("unrelated-failure", CapabilityManifest.empty(),
                context -> { throw new IllegalStateException("activation failed"); });

        assertThrows(Exception.class, () -> manager.attach(failing, null));

        assertEquals(DynamicPluginState.ACTIVE, manager.statuses().get("stable").state());
        assertEquals(stableGeneration,
                manager.statuses().get("stable").activationGeneration());
        assertEquals("still-active", services.findSingleton(scope, String.class).orElseThrow());
        assertFalse(manager.statuses().containsKey("unrelated-failure"));
        manager.close();
    }

    @Test
    void closeRequestedByLifecycleListenerRunsAfterTheCurrentOperation() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        ServiceScope scope = ServiceScope.global("global");
        RuntimeEventBus events = new RuntimeEventBus();
        DynamicPluginManager manager = new DynamicPluginManager(services, events, scope);
        AtomicInteger stops = new AtomicInteger();
        events.subscribe(DynamicPluginManager.DynamicPluginLifecycleEvent.class, event -> {
            if (!event.pluginId().equals("close-root")
                    || event.state() != DynamicPluginState.DISCOVERED) return;
            try {
                manager.close();
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });
        CodePilotPlugin root = plugin("close-root", new CapabilityManifest(
                Set.of(new CapabilityOffer(CapabilityKey.of(String.class), "1.0.0", true)),
                Set.of()), context -> {
            Registration service = context.registerSingleton(String.class, "temporary");
            return Registration.once(() -> {
                service.close();
                stops.incrementAndGet();
            });
        });

        assertEquals(DynamicPluginState.ACTIVE, manager.attach(root, null).state());
        assertTrue(manager.statuses().isEmpty());
        assertTrue(services.findSingleton(scope, String.class).isEmpty());
        assertEquals(1, stops.get());
        assertEquals(1, manager.metrics().queuedManagementOperations());
        assertThrows(IllegalStateException.class, () -> manager.attach(
                plugin("after-close", CapabilityManifest.empty(),
                        context -> Registration.noop()), null));
        assertEquals(0, events.health().deliveryFailures());
    }

    @Test
    void stagedServicesBecomeVisibleTogetherOnlyAfterMountCompletes() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        ServiceScope global = ServiceScope.global("global");
        DynamicPluginManager manager = new DynamicPluginManager(
                services, new RuntimeEventBus(), global);
        CountDownLatch staged = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CodePilotPlugin plugin = plugin("atomic", new CapabilityManifest(Set.of(
                new CapabilityOffer(CapabilityKey.of(String.class), "1.0.0", true),
                new CapabilityOffer(CapabilityKey.of(Integer.class), "1.0.0", true)), Set.of()), context -> {
            context.registerSingleton(String.class, "ready");
            context.registerSingleton(Integer.class, 7);
            staged.countDown();
            assertTrue(release.await(2, TimeUnit.SECONDS));
            return Registration.noop();
        });

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var activation = executor.submit(() -> manager.attach(plugin, null));
            assertTrue(staged.await(2, TimeUnit.SECONDS));
            assertTrue(services.findSingleton(global, String.class).isEmpty());
            assertTrue(services.findSingleton(global, Integer.class).isEmpty());
            release.countDown();
            assertEquals(DynamicPluginState.ACTIVE,
                    activation.get(2, TimeUnit.SECONDS).state());
        }
        assertEquals("ready", services.findSingleton(global, String.class).orElseThrow());
        assertEquals(7, services.findSingleton(global, Integer.class).orElseThrow());
        manager.detach("atomic", DetachMode.CASCADE);
        assertEquals(0, services.layerCount());
        manager.close();
    }

    @Test
    void reportsCapabilityDependencyCycleInsteadOfPlainMissingDependency() throws Exception {
        CapabilityKey A = new CapabilityKey(Runnable.class, "a");
        CapabilityKey B = new CapabilityKey(Runnable.class, "b");
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        CodePilotPlugin first = plugin("first", new CapabilityManifest(
                Set.of(new CapabilityOffer(A, "1.0.0", true)),
                Set.of(CapabilityRequirement.required(B))), context -> Registration.noop());
        CodePilotPlugin second = plugin("second", new CapabilityManifest(
                Set.of(new CapabilityOffer(B, "1.0.0", true)),
                Set.of(CapabilityRequirement.required(A))), context -> Registration.noop());

        assertEquals(DynamicPluginState.WAITING, manager.attach(first, null).state());
        assertTrue(manager.attach(second, null).reason()
                .startsWith("dependency-cycle:java.lang.Runnable/a"));
        manager.close();
    }

    @Test
    void replacesProviderAndReactivatesExistingConsumers() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        AtomicInteger mounts = new AtomicInteger();
        AtomicInteger stops = new AtomicInteger();
        CodePilotPlugin provider = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()), context ->
                context.registerProvider(Runnable.class, "clock", () -> { }));
        CodePilotPlugin consumer = plugin("consumer", new CapabilityManifest(Set.of(),
                Set.of(CapabilityRequirement.required(CLOCK))), context -> {
            mounts.incrementAndGet();
            return Registration.once(stops::incrementAndGet);
        });
        manager.attach(provider, null);
        manager.attach(consumer, null);

        CodePilotPlugin replacement = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "2.0.0", true)), Set.of()), context ->
                context.registerProvider(Runnable.class, "clock", () -> { }));
        assertEquals(DynamicPluginState.ACTIVE, manager.replace("provider", replacement, null).state());
        assertEquals(DynamicPluginState.ACTIVE, manager.statuses().get("consumer").state());
        assertEquals(2, mounts.get());
        assertEquals(1, stops.get());
        manager.close();
    }

    @Test
    void failedReplacementRestoresOriginalProvider() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        CodePilotPlugin provider = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()), context ->
                context.registerProvider(Runnable.class, "clock", () -> { }));
        manager.attach(provider, null);
        CodePilotPlugin failing = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "2.0.0", true)), Set.of()), context -> {
            throw new IllegalStateException("replacement failed");
        });
        assertThrows(Exception.class, () -> manager.replace("provider", failing, null));
        assertEquals(DynamicPluginState.ACTIVE, manager.statuses().get("provider").state());
        assertEquals("1.0.0", manager.statuses().get("provider").version());
        manager.close();
    }

    @Test
    void failedReplacementAndFailedRestoreExposeExplicitDegradedState() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        ServiceScope scope = ServiceScope.global("global");
        DynamicPluginManager manager = new DynamicPluginManager(
                services, new RuntimeEventBus(), scope);
        AtomicInteger originalMounts = new AtomicInteger();
        CodePilotPlugin original = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()), context -> {
            if (originalMounts.incrementAndGet() > 1) {
                throw new IllegalStateException("original restore failed");
            }
            return context.registerProvider(Runnable.class, "clock", () -> { });
        });
        manager.attach(original, null);
        CodePilotPlugin failingReplacement = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "2.0.0", true)), Set.of()), context -> {
            throw new IllegalArgumentException("replacement activation failed");
        });

        PluginLoadException failure = assertThrows(PluginLoadException.class,
                () -> manager.replace("provider", failingReplacement, null));

        DynamicPluginStatus degraded = manager.statuses().get("provider");
        assertEquals(DynamicPluginState.FAILED, degraded.state());
        assertEquals(DynamicPluginReasonCode.REPLACEMENT_RESTORE_FAILED,
                degraded.reasonCode());
        assertEquals(DynamicPluginTrigger.REPLACE, degraded.trigger());
        assertFalse(degraded.failureType().isBlank());
        assertTrue(failure.getCause().getSuppressed().length > 0);
        assertTrue(services.findProvider(scope, Runnable.class, "clock").isEmpty());
        manager.close();
    }

    @Test
    void capabilityDirectoryExposesOwnerVersionScopeAndLeaseGeneration() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        manager.attach(plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "2.1.0", true)), Set.of()), context ->
                context.registerProvider(Runnable.class, "clock", () -> { })), null);

        CapabilityRegistry registry = manager.capabilities();
        assertSame(registry, manager.capabilities(),
                "unchanged capability snapshots should be reused");
        assertEquals(1, registry.candidates(CLOCK).size());
        assertEquals("provider", registry.candidates(CLOCK).getFirst().pluginId());
        assertEquals("2.1.0", registry.candidates(CLOCK).getFirst().offer().version());
        assertEquals(ServiceScope.global("global"), registry.candidates(CLOCK).getFirst().scope());
        try (CapabilityLease<Runnable> lease = manager.<Runnable>ref(CLOCK).acquire()) {
            assertTrue(lease.generation() > 0);
        }
        manager.detach("provider", DetachMode.CASCADE);
        assertNotSame(registry, manager.capabilities(),
                "published capability changes must invalidate the snapshot");
        assertTrue(manager.capabilities().candidates(CLOCK).isEmpty());
        manager.close();
    }

    @Test
    void activationAuditRecordsOnlyRegisteredAndResolvedInterfaceKeys() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        manager.attach(plugin("dependencies", new CapabilityManifest(Set.of(
                new CapabilityOffer(CapabilityKey.of(String.class), "1.0.0", false),
                new CapabilityOffer(CLOCK, "1.0.0", false)), Set.of()), context -> {
            context.registerSingleton(String.class, "sensitive-service-value");
            context.registerProvider(Runnable.class, "clock", () -> { });
            return Registration.noop();
        }), null);
        CapabilityKey integer = CapabilityKey.of(Integer.class);
        manager.attach(plugin("audited", new CapabilityManifest(
                Set.of(new CapabilityOffer(integer, "1.0.0", false)), Set.of()), context -> {
            context.findSingleton(String.class).orElseThrow();
            context.findProvider(Runnable.class, "clock").orElseThrow();
            context.providers(Runnable.class);
            return context.registerSingleton(Integer.class, 7);
        }), null);

        PluginActivationAudit audit = manager.activationAudits().get("audited");

        assertEquals(Set.of(integer), audit.registeredCapabilities());
        assertEquals(Set.of("singleton:java.lang.String",
                "provider:java.lang.Runnable/clock",
                "providers:java.lang.Runnable/*"), audit.serviceQueries());
        assertTrue(audit.activationGeneration() > 0);
        assertFalse(audit.toString().contains("sensitive-service-value"));
        manager.close();
    }

    @Test
    void exclusiveCapabilityRejectsSecondProviderWithoutAffectingFirst() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        CodePilotPlugin first = plugin("first", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()), context ->
                context.registerProvider(Runnable.class, "clock", () -> { }));
        CodePilotPlugin second = plugin("second", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "2.0.0", true)), Set.of()), context ->
                context.registerProvider(Runnable.class, "clock", () -> { }));
        manager.attach(first, null);
        assertThrows(Exception.class, () -> manager.attach(second, null));
        assertEquals(List.of("first"), manager.activePluginIds());
        manager.close();
    }

    @Test
    void declaredCapabilityMustHaveAStagedRegistration() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        DynamicPluginManager manager = new DynamicPluginManager(
                services, new RuntimeEventBus(), ServiceScope.global("global"));
        CapabilityKey declared = new CapabilityKey(Runnable.class, "declared");
        CodePilotPlugin invalid = plugin("invalid", new CapabilityManifest(
                Set.of(new CapabilityOffer(declared, "1.0.0", true)), Set.of()),
                context -> Registration.noop());

        assertThrows(Exception.class, () -> manager.attach(invalid, null));
        assertTrue(services.findProvider(ServiceScope.global("global"), Runnable.class, "declared").isEmpty());
        manager.close();
    }

    @Test
    void declaredCapabilityCannotBeSatisfiedByAnotherPluginsExistingRegistration()
            throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        ServiceScope scope = ServiceScope.global("global");
        DynamicPluginManager manager = new DynamicPluginManager(
                services, new RuntimeEventBus(), scope);
        CapabilityKey shared = CapabilityKey.of(String.class);
        manager.attach(plugin("real-provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(shared, "1.0.0", false)), Set.of()),
                context -> context.registerSingleton(String.class, "real")), null);
        CodePilotPlugin falseProvider = plugin("false-provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(shared, "2.0.0", false)), Set.of()),
                context -> Registration.noop());

        Exception failure = assertThrows(Exception.class,
                () -> manager.attach(falseProvider, null));

        assertTrue(failure.getCause().getMessage()
                .contains("declared capability was not registered"));
        assertEquals("real", services.findSingleton(scope, String.class).orElseThrow());
        assertFalse(manager.statuses().containsKey("false-provider"));
        manager.close();
    }

    @Test
    void managementRequestIdsAreIdempotentAndCannotChangeOperation() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        AtomicInteger mounts = new AtomicInteger();
        CodePilotPlugin provider = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()), context -> {
            mounts.incrementAndGet();
            return context.registerProvider(Runnable.class, "clock", () -> { });
        });

        DynamicPluginStatus first = manager.attach("request-1", provider, null);
        DynamicPluginStatus duplicate = manager.attach("request-1", provider, null);
        assertEquals(first, duplicate);
        assertEquals(1, mounts.get());
        assertThrows(IllegalArgumentException.class,
                () -> manager.detach("request-1", "provider", DetachMode.CASCADE));

        DynamicPluginStatus removed = manager.detach("request-2", "provider", DetachMode.CASCADE);
        assertEquals(removed, manager.detach("request-2", "provider", DetachMode.CASCADE));
        manager.close();
    }

    @Test
    void capabilitySelectionIsVersionAwareAndReportsTies() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        CapabilityKey firstKey = new CapabilityKey(Runnable.class, "first");
        CapabilityKey secondKey = new CapabilityKey(Runnable.class, "second");
        manager.attach(plugin("first", new CapabilityManifest(
                Set.of(new CapabilityOffer(firstKey, "1.0.0", false)), Set.of()), context ->
                context.registerProvider(Runnable.class, "first", () -> { })), null);
        manager.attach(plugin("second", new CapabilityManifest(
                Set.of(new CapabilityOffer(secondKey, "2.0.0", false)), Set.of()), context ->
                context.registerProvider(Runnable.class, "second", () -> { })), null);

        CapabilityRequirement highest = new CapabilityRequirement(
                new CapabilityKey(Runnable.class, ""), "", RequirementKind.REQUIRED,
                SelectionPolicy.HIGHEST_COMPATIBLE_VERSION);
        assertEquals("second", manager.capabilities().select(highest, List.of()).getFirst().pluginId());
        CapabilityRequirement preferred = new CapabilityRequirement(
                new CapabilityKey(Runnable.class, ""), "", RequirementKind.REQUIRED,
                SelectionPolicy.PREFERRED_THEN_VERSION);
        assertEquals("first", manager.capabilities().select(preferred, List.of("first")).getFirst().pluginId());
        CapabilityRequirement all = new CapabilityRequirement(
                new CapabilityKey(Runnable.class, ""), "", RequirementKind.REQUIRED,
                SelectionPolicy.ALL);
        assertEquals(List.of("first", "second"), manager.capabilities().select(all, List.of()).stream()
                .map(CapabilityProvider::pluginId).toList());
        CapabilityRequirement exact = new CapabilityRequirement(secondKey, "",
                RequirementKind.REQUIRED, SelectionPolicy.EXACT_QUALIFIER);
        assertEquals("second", manager.capabilities().select(exact, List.of()).getFirst().pluginId());
        manager.close();
    }

    @Test
    void configuredProviderPreferenceControlsActualConsumerBinding() throws Exception {
        DynamicPluginRuntimeConfig config = new DynamicPluginRuntimeConfig(
                true, Duration.ofSeconds(1), 1_024,
                Map.of(Runnable.class.getName(), List.of("first")),
                DynamicPluginRetryPolicy.defaults());
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"), config);
        CapabilityKey firstKey = new CapabilityKey(Runnable.class, "first");
        CapabilityKey secondKey = new CapabilityKey(Runnable.class, "second");
        manager.attach(plugin("first", new CapabilityManifest(
                Set.of(new CapabilityOffer(firstKey, "1.0.0", false)), Set.of()), context ->
                context.registerProvider(Runnable.class, "first", () -> { })), null);
        manager.attach(plugin("second", new CapabilityManifest(
                Set.of(new CapabilityOffer(secondKey, "2.0.0", false)), Set.of()), context ->
                context.registerProvider(Runnable.class, "second", () -> { })), null);
        CapabilityRequirement preferred = new CapabilityRequirement(
                CapabilityKey.of(Runnable.class), "", RequirementKind.REQUIRED,
                SelectionPolicy.PREFERRED_THEN_VERSION);
        DynamicPluginStatus consumer = manager.attach(plugin("consumer",
                new CapabilityManifest(Set.of(), Set.of(preferred)),
                context -> Registration.noop()), null);

        assertEquals(DynamicPluginState.ACTIVE, consumer.state());
        assertEquals("first", consumer.bindings().getFirst().providers().getFirst().pluginId());

        manager.close();
    }

    @Test
    void ambiguousRequiredCapabilityKeepsConsumerWaiting() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        manager.attach(plugin("first", new CapabilityManifest(Set.of(new CapabilityOffer(
                new CapabilityKey(Runnable.class, "first"), "1.0.0", false)), Set.of()),
                context -> context.registerProvider(Runnable.class, "first", () -> { })), null);
        manager.attach(plugin("second", new CapabilityManifest(Set.of(new CapabilityOffer(
                new CapabilityKey(Runnable.class, "second"), "1.0.0", false)), Set.of()),
                context -> context.registerProvider(Runnable.class, "second", () -> { })), null);
        CapabilityRequirement highest = new CapabilityRequirement(
                CapabilityKey.of(Runnable.class), "", RequirementKind.REQUIRED,
                SelectionPolicy.HIGHEST_COMPATIBLE_VERSION);

        DynamicPluginStatus consumer = manager.attach(plugin("ambiguous-consumer",
                new CapabilityManifest(Set.of(), Set.of(highest)),
                context -> Registration.noop()), null);

        assertEquals(DynamicPluginState.WAITING, consumer.state());
        assertEquals(DynamicPluginReasonCode.AMBIGUOUS_CAPABILITY, consumer.reasonCode());
        assertEquals(CapabilityBindingState.AMBIGUOUS, consumer.bindings().getFirst().state());
        assertTrue(consumer.reason().contains("first@1.0.0"));
        assertTrue(consumer.reason().contains("second@1.0.0"));

        manager.close();
    }

    @Test
    void reconciliationActionLimitPreservesProgressAndLaterRunConverges() throws Exception {
        DynamicPluginRuntimeConfig config = new DynamicPluginRuntimeConfig(
                true, Duration.ofSeconds(1), 16, Map.of(),
                DynamicPluginRetryPolicy.defaults());
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"), config);
        for (int index = 0; index < 17; index++) {
            manager.attach(plugin("consumer-" + index,
                    new CapabilityManifest(Set.of(), Set.of(CapabilityRequirement.required(CLOCK))),
                    context -> Registration.noop()), null);
        }
        CodePilotPlugin provider = plugin("limited-provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()),
                context -> context.registerProvider(Runnable.class, "clock", () -> { }));

        PluginLoadException limited = assertThrows(PluginLoadException.class,
                () -> manager.attach(provider, null));
        assertTrue(limited.getMessage().contains("action limit"));
        assertFalse(manager.snapshot().stable());
        assertTrue(manager.statuses().containsKey("limited-provider"));
        String waiting = manager.statuses().values().stream()
                .filter(status -> status.id().startsWith("consumer-"))
                .filter(status -> status.state() == DynamicPluginState.WAITING)
                .map(DynamicPluginStatus::id).findFirst().orElseThrow();

        manager.retry(waiting);

        assertTrue(manager.snapshot().stable());
        assertEquals(18, manager.activePluginIds().size());
        manager.close();
    }

    @Test
    void versionMismatchReportsConstraintAndActualCandidates() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        CodePilotPlugin provider = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", false)), Set.of()), context ->
                context.registerProvider(Runnable.class, "clock", () -> { }));
        CapabilityRequirement newer = new CapabilityRequirement(CLOCK, ">=2.0.0",
                RequirementKind.REQUIRED, SelectionPolicy.EXACT_QUALIFIER);
        CodePilotPlugin consumer = plugin("consumer", new CapabilityManifest(
                Set.of(), Set.of(newer)), context -> Registration.noop());
        manager.attach(provider, null);

        DynamicPluginStatus waiting = manager.attach(consumer, null);
        assertEquals(DynamicPluginState.WAITING, waiting.state());
        assertTrue(waiting.reason().contains("requires=>=2.0.0"));
        assertTrue(waiting.reason().contains("provider@1.0.0"));
        CapabilityBinding binding = waiting.bindings().getFirst();
        assertEquals(CapabilityBindingState.MISSING, binding.state());
        assertEquals("provider", binding.providers().getFirst().pluginId());
        manager.close();
    }

    @Test
    void narrowerScopeOverridesParentWithoutExclusiveConflictOrUpwardLeak() throws Exception {
        ServiceScope global = ServiceScope.global("global");
        ServiceScope profile = global.child("profile", ScopeType.PROFILE);
        ServiceScope agent = profile.child("agent", ScopeType.AGENT);
        ServiceScope siblingAgent = profile.child("agent-sibling", ScopeType.AGENT);
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), agent);
        CapabilityKey scoped = CapabilityKey.of(java.util.function.Supplier.class);
        manager.attach(scopedProvider("global-provider", scoped, ScopeType.GLOBAL, "global"), null);
        manager.attach(scopedProvider("agent-provider", scoped, ScopeType.AGENT, "agent"), null);
        CapabilityRequirement requirement = CapabilityRequirement.required(scoped);

        assertEquals("agent-provider", manager.capabilities()
                .select(requirement, List.of(), agent).getFirst().pluginId());
        assertEquals("global-provider", manager.capabilities()
                .select(requirement, List.of(), global).getFirst().pluginId());
        assertEquals("global-provider", manager.capabilities()
                .select(requirement, List.of(), siblingAgent).getFirst().pluginId());
        try (CapabilityLease<java.util.function.Supplier<String>> lease =
                     manager.<java.util.function.Supplier<String>>ref(scoped).acquire()) {
            assertEquals("agent", lease.service().get());
        }
        manager.detach("agent-provider", DetachMode.CASCADE);
        try (CapabilityLease<java.util.function.Supplier<String>> lease =
                     manager.<java.util.function.Supplier<String>>ref(scoped).acquire()) {
            assertEquals("global", lease.service().get());
        }
        manager.close();
    }

    @Test
    void dependencyResolutionUsesConsumerScopeAndProfilesRemainIsolated() throws Exception {
        ServiceScope global = ServiceScope.global("global");
        ServiceScope profileA = global.child("profile-a", ScopeType.PROFILE);
        ServiceScope agentA = profileA.child("agent-a", ScopeType.AGENT);
        ServiceScope profileB = global.child("profile-b", ScopeType.PROFILE);
        ServiceScope agentB = profileB.child("agent-b", ScopeType.AGENT);
        ServiceRegistry services = new ServiceRegistry();
        DynamicPluginManager manager = new DynamicPluginManager(
                services, new RuntimeEventBus(), agentA);
        CapabilityKey scoped = CapabilityKey.of(java.util.function.Supplier.class);
        CapabilityRequirement required = CapabilityRequirement.required(scoped);
        AtomicInteger consumerMounts = new AtomicInteger();
        CodePilotPlugin globalConsumer = new CodePilotPlugin() {
            @Override public PluginDescriptor descriptor() {
                return new PluginDescriptor("global-consumer", "1.0.0", Set.of(), Set.of(),
                        Set.of(ScopeType.GLOBAL), Void.class);
            }

            @Override public CapabilityManifest capabilities() {
                return new CapabilityManifest(Set.of(), Set.of(required));
            }

            @Override public Registration mount(PluginContext context) {
                consumerMounts.incrementAndGet();
                return Registration.noop();
            }
        };

        manager.attach(scopedProvider("agent-provider", scoped,
                ScopeType.AGENT, "agent-a"), null);
        DynamicPluginStatus waiting = manager.attach(globalConsumer, null);
        assertEquals(DynamicPluginState.WAITING, waiting.state());
        assertEquals(0, consumerMounts.get());

        manager.attach(scopedProvider("global-provider", scoped,
                ScopeType.GLOBAL, "global"), null);
        assertEquals(DynamicPluginState.ACTIVE,
                manager.statuses().get("global-consumer").state());
        assertEquals("global-provider", manager.statuses().get("global-consumer")
                .bindings().getFirst().providers().getFirst().pluginId());
        assertEquals(1, consumerMounts.get());

        manager.attach(scopedProvider("profile-a-provider", scoped,
                ScopeType.PROFILE, "profile-a"), null);
        assertEquals("profile-a-provider", manager.capabilities()
                .select(required, List.of(), profileA).getFirst().pluginId());
        assertEquals("agent-provider", manager.capabilities()
                .select(required, List.of(), agentA).getFirst().pluginId());
        assertEquals("global-provider", manager.capabilities()
                .select(required, List.of(), profileB).getFirst().pluginId());
        assertEquals("global-provider", manager.capabilities()
                .select(required, List.of(), agentB).getFirst().pluginId());
        assertEquals("profile-a", ((java.util.function.Supplier<?>) services
                .findSingleton(profileA, java.util.function.Supplier.class).orElseThrow()).get());
        assertEquals("agent-a", ((java.util.function.Supplier<?>) services
                .findSingleton(agentA, java.util.function.Supplier.class).orElseThrow()).get());
        assertEquals("global", ((java.util.function.Supplier<?>) services
                .findSingleton(agentB, java.util.function.Supplier.class).orElseThrow()).get());
        manager.close();
    }

    @Test
    void childManagersShareParentCapabilitiesWithoutCrossCoordinatingSiblings() throws Exception {
        ServiceScope global = ServiceScope.global("global");
        ServiceScope profile = global.child("profile", ScopeType.PROFILE);
        ServiceScope agentA = profile.child("agent-a", ScopeType.AGENT);
        ServiceScope agentB = profile.child("agent-b", ScopeType.AGENT);
        ServiceScope agentC = profile.child("agent-c", ScopeType.AGENT);
        ServiceRegistry services = new ServiceRegistry();
        DynamicPluginManager profileManager = new DynamicPluginManager(
                services, new RuntimeEventBus(), profile);
        DynamicPluginManager managerA = profileManager.createChild(agentA);
        DynamicPluginManager managerB = profileManager.createChild(agentB);
        DynamicPluginManager managerC = profileManager.createChild(agentC);
        CapabilityKey scoped = CapabilityKey.of(java.util.function.Supplier.class);
        CapabilityRequirement required = CapabilityRequirement.required(scoped);
        AtomicInteger mountsA = new AtomicInteger();
        AtomicInteger stopsA = new AtomicInteger();
        AtomicInteger mountsB = new AtomicInteger();
        AtomicInteger stopsB = new AtomicInteger();

        CodePilotPlugin consumerA = scopedPlugin("scoped-consumer", ScopeType.AGENT,
                new CapabilityManifest(
                Set.of(), Set.of(required)), context -> {
            mountsA.incrementAndGet();
            return Registration.once(stopsA::incrementAndGet);
        });
        CodePilotPlugin consumerB = scopedPlugin("scoped-consumer", ScopeType.AGENT,
                new CapabilityManifest(
                Set.of(), Set.of(required)), context -> {
            mountsB.incrementAndGet();
            return Registration.once(stopsB::incrementAndGet);
        });
        assertEquals(DynamicPluginState.WAITING, managerA.attach(consumerA, null).state());
        assertEquals(DynamicPluginState.WAITING, managerB.attach(consumerB, null).state());
        CapabilityKey unrelated = new CapabilityKey(Runnable.class, "unrelated");
        assertEquals(DynamicPluginState.WAITING, managerC.attach(scopedPlugin(
                "unrelated-consumer", ScopeType.AGENT,
                new CapabilityManifest(Set.of(), Set.of(
                        CapabilityRequirement.required(unrelated))),
                context -> Registration.noop()), null).state());
        long unrelatedVersion = managerC.reconciliationVersion();

        profileManager.attach(scopedProvider("profile-provider", scoped,
                ScopeType.PROFILE, "profile"), null);
        assertEquals(DynamicPluginState.ACTIVE,
                managerA.statuses().get("scoped-consumer").state());
        assertEquals(DynamicPluginState.ACTIVE,
                managerB.statuses().get("scoped-consumer").state());
        assertEquals(unrelatedVersion, managerC.reconciliationVersion());
        try (CapabilityLease<java.util.function.Supplier<String>> lease =
                     managerA.<java.util.function.Supplier<String>>ref(scoped).acquire()) {
            assertEquals("profile", lease.service().get());
            assertEquals(1, profileManager.metrics().activeLeases());
        }
        assertEquals(0, profileManager.metrics().activeLeases());

        long siblingVersion = managerB.reconciliationVersion();
        managerA.attach(scopedProvider("agent-provider", scoped,
                ScopeType.AGENT, "agent-a"), null);
        assertEquals(2, mountsA.get());
        assertEquals(1, stopsA.get());
        assertEquals("agent-provider", managerA.statuses().get("scoped-consumer")
                .bindings().getFirst().providers().getFirst().pluginId());
        assertEquals(siblingVersion, managerB.reconciliationVersion());
        assertEquals(unrelatedVersion, managerC.reconciliationVersion());

        profileManager.detach("profile-provider", DetachMode.CASCADE);
        assertEquals(DynamicPluginState.ACTIVE,
                managerA.statuses().get("scoped-consumer").state());
        assertEquals(DynamicPluginState.WAITING,
                managerB.statuses().get("scoped-consumer").state());
        assertEquals(1, mountsB.get());
        assertEquals(1, stopsB.get());
        assertEquals(unrelatedVersion, managerC.reconciliationVersion());
        try (CapabilityLease<java.util.function.Supplier<String>> lease =
                     managerA.<java.util.function.Supplier<String>>ref(scoped).acquire()) {
            assertEquals("agent-a", lease.service().get());
        }

        profileManager.close();
        assertTrue(services.findSingleton(agentA,
                java.util.function.Supplier.class).isEmpty());
        assertThrows(IllegalStateException.class, () -> managerA.attach(
                plugin("after-close", CapabilityManifest.empty(),
                        context -> Registration.noop()), null));
        assertThrows(IllegalStateException.class, () -> managerB.attach(
                plugin("after-close", CapabilityManifest.empty(),
                        context -> Registration.noop()), null));
        assertThrows(IllegalStateException.class, () -> managerC.attach(
                plugin("after-close", CapabilityManifest.empty(),
                        context -> Registration.noop()), null));
    }

    @Test
    void descendantDependenciesParticipateInParentDetachSafetyChecks() throws Exception {
        ServiceScope global = ServiceScope.global("global");
        ServiceScope profile = global.child("profile", ScopeType.PROFILE);
        ServiceScope agent = profile.child("agent", ScopeType.AGENT);
        DynamicPluginManager profileManager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), profile);
        DynamicPluginManager agentManager = profileManager.createChild(agent);
        CapabilityKey scoped = CapabilityKey.of(java.util.function.Supplier.class);
        CapabilityRequirement required = CapabilityRequirement.required(scoped);
        profileManager.attach(scopedProvider("profile-provider", scoped,
                ScopeType.PROFILE, "profile"), null);
        AtomicInteger stops = new AtomicInteger();
        agentManager.attach(scopedPlugin("dynamic-consumer", ScopeType.AGENT,
                new CapabilityManifest(Set.of(), Set.of(required)), context ->
                        Registration.once(stops::incrementAndGet)), null);

        PluginLoadException requiredFailure = assertThrows(PluginLoadException.class,
                () -> profileManager.detach("profile-provider",
                        DetachMode.REJECT_IF_REQUIRED));
        assertTrue(requiredFailure.getMessage().contains("agent:dynamic-consumer"));
        assertEquals(DynamicPluginState.ACTIVE,
                profileManager.statuses().get("profile-provider").state());
        assertEquals(DynamicPluginState.ACTIVE,
                agentManager.statuses().get("dynamic-consumer").state());
        assertEquals(0, stops.get());

        agentManager.detach("dynamic-consumer", DetachMode.CASCADE);
        agentManager.adoptStatic(scopedPlugin("static-consumer", ScopeType.AGENT,
                new CapabilityManifest(Set.of(), Set.of(required)),
                context -> Registration.noop()));
        PluginLoadException staticFailure = assertThrows(PluginLoadException.class,
                () -> profileManager.detach("profile-provider", DetachMode.CASCADE));
        assertTrue(staticFailure.getMessage().contains("agent:static-consumer"));
        assertEquals(DynamicPluginState.ACTIVE,
                profileManager.statuses().get("profile-provider").state());
        agentManager.close();
        assertEquals(DynamicPluginState.REMOVED,
                profileManager.detach("profile-provider", DetachMode.CASCADE).state());
        profileManager.close();
    }

    @Test
    void newParentProviderCannotSilentlyRebindStaticDescendantConsumer() throws Exception {
        ServiceScope global = ServiceScope.global("global");
        ServiceScope profile = global.child("profile", ScopeType.PROFILE);
        ServiceScope agent = profile.child("agent", ScopeType.AGENT);
        DynamicPluginManager profileManager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), profile);
        DynamicPluginManager agentManager = profileManager.createChild(agent);
        CapabilityKey scoped = CapabilityKey.of(java.util.function.Supplier.class);
        CapabilityRequirement highest = new CapabilityRequirement(scoped, ">=1.0.0",
                RequirementKind.REQUIRED, SelectionPolicy.HIGHEST_COMPATIBLE_VERSION);
        profileManager.attach(scopedProvider("low-provider", scoped, ScopeType.PROFILE,
                "low", "1.0.0", false), null);
        agentManager.adoptStatic(scopedPlugin("static-consumer", ScopeType.AGENT,
                new CapabilityManifest(Set.of(), Set.of(highest)),
                context -> Registration.noop()));

        PluginLoadException failure = assertThrows(PluginLoadException.class,
                () -> profileManager.attach(scopedProvider("high-provider", scoped,
                        ScopeType.PROFILE, "high", "2.0.0", false), null));
        assertTrue(failure.getCause().getMessage().contains("agent:static-consumer"));
        assertFalse(profileManager.statuses().containsKey("high-provider"));
        assertEquals("low-provider", agentManager.statuses().get("static-consumer")
                .bindings().getFirst().providers().getFirst().pluginId());
        profileManager.close();
    }

    @Test
    void capabilityEventsArePublishedOnlyAfterActivationAndRemoval() throws Exception {
        RuntimeEventBus bus = new RuntimeEventBus();
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), bus, ServiceScope.global("global"));
        java.util.List<DynamicPluginManager.DynamicCapabilityEvent> events = new java.util.ArrayList<>();
        Registration subscription = bus.subscribe(DynamicPluginManager.DynamicCapabilityEvent.class, events::add);
        CodePilotPlugin provider = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()), context ->
                context.registerProvider(Runnable.class, "clock", () -> { }));
        manager.attach(provider, null);
        assertEquals(1, events.size());
        assertTrue(events.getFirst().available());
        manager.detach("provider", DetachMode.CASCADE);
        assertEquals(2, events.size());
        assertTrue(!events.getLast().available());
        subscription.close();
        manager.close();
    }

    @Test
    void dynamicChangeSequenceIsExplainableFromSnapshotsAndLowSensitivityEvents()
            throws Exception {
        RuntimeEventBus events = new RuntimeEventBus();
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), events, ServiceScope.global("global"));
        List<DynamicPluginManager.DynamicPluginLifecycleEvent> lifecycle = new ArrayList<>();
        List<DynamicPluginManager.DynamicCapabilityEvent> capabilities = new ArrayList<>();
        events.subscribe(DynamicPluginManager.DynamicPluginLifecycleEvent.class, lifecycle::add);
        events.subscribe(DynamicPluginManager.DynamicCapabilityEvent.class, capabilities::add);
        CodePilotPlugin consumer = plugin("explain-consumer", new CapabilityManifest(Set.of(),
                Set.of(CapabilityRequirement.required(CLOCK))),
                context -> Registration.noop());
        CodePilotPlugin provider = plugin("explain-provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", false)), Set.of()),
                context -> context.registerProvider(Runnable.class, "clock", () -> { }));

        DynamicPluginStatus waiting = manager.attach(consumer, null);
        assertEquals(DynamicPluginState.WAITING, waiting.state());
        assertEquals(DynamicPluginReasonCode.MISSING_CAPABILITY, waiting.reasonCode());
        assertEquals(DynamicPluginState.ACTIVE, manager.attach(provider, null).state());
        assertEquals(DynamicPluginState.ACTIVE,
                manager.statuses().get("explain-consumer").state());
        DynamicPluginStatus removed = manager.detach("explain-provider", DetachMode.CASCADE);

        DynamicPluginStatus waitingAgain = manager.statuses().get("explain-consumer");
        assertEquals(DynamicPluginState.REMOVED, removed.state());
        assertEquals(DynamicPluginState.WAITING, waitingAgain.state());
        assertEquals(DynamicPluginReasonCode.MISSING_CAPABILITY,
                waitingAgain.reasonCode());
        assertEquals(DynamicPluginTrigger.DETACH, waitingAgain.trigger());
        assertTrue(manager.snapshot().stable());
        assertTrue(lifecycle.stream().anyMatch(event ->
                event.pluginId().equals("explain-consumer")
                        && event.state() == DynamicPluginState.WAITING
                        && event.reason().startsWith("missing-capability:")));
        assertTrue(lifecycle.stream().anyMatch(event ->
                event.pluginId().equals("explain-provider")
                        && event.state() == DynamicPluginState.REMOVED));
        assertTrue(capabilities.stream().anyMatch(event -> event.available()
                && event.pluginId().equals("explain-provider")));
        assertTrue(capabilities.stream().anyMatch(event -> !event.available()
                && event.pluginId().equals("explain-provider")));
        assertTrue(lifecycle.stream().allMatch(event -> event.reconciliationVersion() >= 0));
        assertTrue(capabilities.stream().allMatch(event ->
                event.reconciliationVersion() >= 0 && event.capabilitySnapshotVersion() > 0));
        manager.close();
    }

    @Test
    void quiesceTimeoutReleasesRegistrationsAndAllowsRetryAfterLeaseRelease() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        DynamicPluginManager manager = new DynamicPluginManager(
                services, new RuntimeEventBus(), ServiceScope.global("global"), Duration.ofMillis(20));
        AtomicBoolean cancellationRequested = new AtomicBoolean();
        CodePilotPlugin provider = new CodePilotPlugin() {
            @Override public PluginDescriptor descriptor() { return PluginDescriptor.of("provider", "1.0.0"); }
            @Override public CapabilityManifest capabilities() { return new CapabilityManifest(
                    Set.of(new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()); }
            @Override public CapabilityCancellationStrategy cancellationStrategy(CapabilityKey key) {
                return request -> cancellationRequested.set(request.key().equals(CLOCK));
            }
            @Override public Registration mount(PluginContext context) {
                return context.registerProvider(Runnable.class, "clock", () -> { });
            }
        };
        manager.attach(provider, null);
        CapabilityLease<Runnable> lease = manager.<Runnable>ref(CLOCK).acquire();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var removal = executor.submit(() -> {
                try {
                    manager.detach("provider", DetachMode.CASCADE);
                } catch (Exception expected) {
                    return expected;
                }
                return null;
            });
            assertTrue(removal.get(2, TimeUnit.SECONDS) != null);
        }
        assertEquals(DynamicPluginState.FAILED, manager.statuses().get("provider").state());
        assertEquals(1, manager.statuses().get("provider").inFlight());
        assertEquals("IllegalStateException", manager.statuses().get("provider").failureType());
        assertEquals(DynamicPluginReasonCode.DEACTIVATION_FAILED,
                manager.statuses().get("provider").reasonCode());
        assertEquals(DynamicPluginTrigger.DETACH, manager.statuses().get("provider").trigger());
        assertTrue(cancellationRequested.get());
        assertTrue(services.findProvider(ServiceScope.global("global"), Runnable.class, "clock").isEmpty());
        lease.close();
        assertEquals(DynamicPluginState.ACTIVE, manager.retry("provider").state());
        manager.close();
    }

    @Test
    void explicitlyRetryableActivationRecoversWithinBoundedBackoff() throws Exception {
        DynamicPluginRetryPolicy policy = new DynamicPluginRetryPolicy(
                3, Duration.ofMillis(10), Duration.ofMillis(20), Duration.ofSeconds(1));
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"),
                Duration.ofSeconds(1), policy);
        AtomicInteger mounts = new AtomicInteger();
        CountDownLatch activated = new CountDownLatch(1);
        CodePilotPlugin plugin = plugin("retryable", CapabilityManifest.empty(), context -> {
            if (mounts.incrementAndGet() < 3) {
                throw new RetryablePluginException("temporary dependency");
            }
            activated.countDown();
            return Registration.noop();
        });

        assertThrows(Exception.class, () -> manager.attach(plugin, null));
        assertTrue(activated.await(2, TimeUnit.SECONDS));
        DynamicPluginStatus status = manager.statuses().get("retryable");
        assertEquals(DynamicPluginState.ACTIVE, status.state());
        assertEquals(2, status.automaticRetryAttempts());
        assertEquals(0, status.nextRetryAtMillis());
        assertEquals(2, manager.metrics().automaticRetryAttempts());
        assertEquals(1, manager.metrics().automaticRetrySuccesses());
        assertEquals(0, manager.metrics().automaticRetryExhausted());

        manager.close();
    }

    @Test
    void automaticRetryStopsAtAttemptLimitAndReportsExhaustion() throws Exception {
        DynamicPluginRetryPolicy policy = new DynamicPluginRetryPolicy(
                2, Duration.ofMillis(10), Duration.ofMillis(10), Duration.ofSeconds(1));
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"),
                Duration.ofSeconds(1), policy);
        CountDownLatch attempts = new CountDownLatch(3);
        CodePilotPlugin plugin = plugin("retry-exhausted", CapabilityManifest.empty(), context -> {
            attempts.countDown();
            throw new RetryablePluginException("still unavailable");
        });

        assertThrows(Exception.class, () -> manager.attach(plugin, null));
        assertTrue(attempts.await(2, TimeUnit.SECONDS));
        DynamicPluginStatus status = manager.statuses().get("retry-exhausted");
        assertEquals(DynamicPluginState.FAILED, status.state());
        assertEquals(DynamicPluginReasonCode.RETRY_EXHAUSTED, status.reasonCode());
        assertEquals(2, status.automaticRetryAttempts());
        assertEquals(0, status.nextRetryAtMillis());
        assertEquals(1, manager.metrics().automaticRetryExhausted());

        manager.close();
    }

    @Test
    void automaticRetryDoesNotScheduleBeyondTotalTimeout() throws Exception {
        DynamicPluginRetryPolicy policy = new DynamicPluginRetryPolicy(
                10, Duration.ofMillis(100), Duration.ofMillis(100), Duration.ofMillis(50));
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"),
                Duration.ofSeconds(1), policy);
        AtomicInteger mounts = new AtomicInteger();
        CodePilotPlugin plugin = plugin("retry-timeout", CapabilityManifest.empty(), context -> {
            mounts.incrementAndGet();
            throw new RetryablePluginException("temporary dependency");
        });

        assertThrows(Exception.class, () -> manager.attach(plugin, null));
        DynamicPluginStatus status = manager.statuses().get("retry-timeout");
        assertEquals(DynamicPluginReasonCode.RETRY_EXHAUSTED, status.reasonCode());
        assertEquals(0, status.nextRetryAtMillis());
        assertEquals(1, mounts.get());
        assertEquals(0, manager.metrics().automaticRetryAttempts());
        assertEquals(1, manager.metrics().automaticRetryExhausted());

        manager.close();
    }

    @Test
    void permanentActivationFailureIsNotAutomaticallyRetried() throws Exception {
        DynamicPluginRetryPolicy policy = new DynamicPluginRetryPolicy(
                3, Duration.ofMillis(10), Duration.ofMillis(20), Duration.ofSeconds(1));
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"),
                Duration.ofSeconds(1), policy);
        AtomicInteger mounts = new AtomicInteger();
        CodePilotPlugin plugin = plugin("permanent", CapabilityManifest.empty(), context -> {
            mounts.incrementAndGet();
            throw new SecurityException("not allowed");
        });

        assertThrows(Exception.class, () -> manager.attach(plugin, null));
        assertEquals(1, mounts.get());
        assertTrue(manager.statuses().isEmpty());
        assertEquals(0, manager.metrics().automaticRetryAttempts());

        manager.close();
    }

    @Test
    void manualRetryRunsImmediatelyAndCancelsScheduledAttempt() throws Exception {
        DynamicPluginRetryPolicy policy = new DynamicPluginRetryPolicy(
                3, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(10));
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"),
                Duration.ofSeconds(1), policy);
        AtomicInteger mounts = new AtomicInteger();
        CodePilotPlugin plugin = plugin("manual-retry", CapabilityManifest.empty(), context -> {
            if (mounts.incrementAndGet() == 1) {
                throw new RetryablePluginException("temporary dependency");
            }
            return Registration.noop();
        });

        assertThrows(Exception.class, () -> manager.attach(plugin, null));
        assertTrue(manager.statuses().get("manual-retry").nextRetryAtMillis() > 0);
        assertEquals(DynamicPluginState.ACTIVE, manager.retry("manual-retry").state());
        assertEquals(2, mounts.get());
        assertEquals(0, manager.metrics().automaticRetryAttempts());

        manager.close();
    }

    @Test
    void closingRuntimeCancelsPendingAutomaticRetry() throws Exception {
        DynamicPluginRetryPolicy policy = new DynamicPluginRetryPolicy(
                2, Duration.ofMillis(200), Duration.ofMillis(200), Duration.ofSeconds(1));
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"),
                Duration.ofSeconds(1), policy);
        CountDownLatch retried = new CountDownLatch(1);
        AtomicInteger mounts = new AtomicInteger();
        CodePilotPlugin plugin = plugin("close-cancels-retry", CapabilityManifest.empty(), context -> {
            if (mounts.incrementAndGet() > 1) retried.countDown();
            throw new RetryablePluginException("temporary dependency");
        });

        assertThrows(Exception.class, () -> manager.attach(plugin, null));
        manager.close();

        assertFalse(retried.await(350, TimeUnit.MILLISECONDS));
        assertEquals(1, mounts.get());
    }

    @Test
    void optionalCapabilityCanOptIntoRestartOnProviderChange() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        CapabilityKey optional = new CapabilityKey(Runnable.class, "optional");
        AtomicInteger mounts = new AtomicInteger();
        CodePilotPlugin consumer = plugin("consumer", new CapabilityManifest(Set.of(),
                Set.of(CapabilityRequirement.optionalRestartOnChange(optional))), context -> {
            mounts.incrementAndGet();
            return Registration.noop();
        });
        CodePilotPlugin provider = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(optional, "1.0.0", false)), Set.of()), context ->
                context.registerProvider(Runnable.class, "optional", () -> { }));

        assertEquals(DynamicPluginState.ACTIVE, manager.attach(consumer, null).state());
        assertEquals(1, mounts.get());
        manager.attach(provider, null);
        assertEquals(2, mounts.get());
        CodePilotPlugin replacement = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(optional, "1.0.0", false)), Set.of()), context ->
                context.registerProvider(Runnable.class, "optional", () -> { }));
        manager.replace("provider", replacement, null);
        assertEquals(3, mounts.get());
        manager.detach("provider", DetachMode.CASCADE);
        assertEquals(4, mounts.get());
        manager.close();
    }

    @Test
    void optionalCapabilityKeepsConsumerActiveByDefault() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        CapabilityKey optional = new CapabilityKey(Runnable.class, "optional");
        AtomicInteger mounts = new AtomicInteger();
        CodePilotPlugin consumer = plugin("consumer", new CapabilityManifest(Set.of(),
                Set.of(CapabilityRequirement.optional(optional))), context -> {
            mounts.incrementAndGet();
            return Registration.noop();
        });
        CodePilotPlugin provider = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(optional, "1.0.0", false)), Set.of()), context ->
                context.registerProvider(Runnable.class, "optional", () -> { }));

        manager.attach(consumer, null);
        manager.attach(provider, null);
        manager.detach("provider", DetachMode.CASCADE);
        assertEquals(1, mounts.get());
        manager.close();
    }

    @Test
    void protectedCapabilitiesRequireExplicitHostAuthorization() throws Exception {
        DynamicPluginSecurityPolicy policy = DynamicPluginSecurityPolicy.of(
                Set.of(Runnable.class), Set.of("authorized"));
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"),
                Duration.ofSeconds(1), policy);
        AtomicInteger mounts = new AtomicInteger();
        CodePilotPlugin denied = plugin("denied", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()), context -> {
            mounts.incrementAndGet();
            return context.registerProvider(Runnable.class, "clock", () -> { });
        });
        CodePilotPlugin authorized = plugin("authorized", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()), context -> {
            mounts.incrementAndGet();
            return context.registerProvider(Runnable.class, "clock", () -> { });
        });

        assertThrows(SecurityException.class, () -> manager.attach(denied, null));
        assertEquals(0, mounts.get());
        assertEquals(DynamicPluginState.ACTIVE, manager.attach(authorized, null).state());
        assertEquals(1, mounts.get());
        ServiceScope agentScope = ServiceScope.global("global")
                .child("agent", ScopeType.AGENT);
        DynamicPluginManager child = manager.createChild(agentScope);
        CodePilotPlugin authorizedChild = scopedPlugin("authorized", ScopeType.AGENT,
                new CapabilityManifest(Set.of(
                        new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()),
                context -> context.registerProvider(Runnable.class, "clock", () -> { }));
        SecurityException childDenied = assertThrows(SecurityException.class,
                () -> child.attach(authorizedChild, null));
        assertTrue(childDenied.getMessage().contains("cannot override protected parent capability"));
        manager.close();
    }

    @Test
    void explicitManagementRequestRequiresAuthorizedCallerAndConfirmation() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        AtomicInteger mounts = new AtomicInteger();
        CodePilotPlugin plugin = plugin("managed", CapabilityManifest.empty(), context -> {
            mounts.incrementAndGet();
            return Registration.noop();
        });

        SecurityException callerDenied = assertThrows(SecurityException.class,
                () -> manager.attach(new DynamicPluginManagementRequest(
                        "request-denied", "model", "managed", true), plugin, null));
        assertTrue(callerDenied.getMessage().contains("not authorized"));

        SecurityException confirmationDenied = assertThrows(SecurityException.class,
                () -> manager.attach(new DynamicPluginManagementRequest(
                        "request-unconfirmed", "host", "managed", false), plugin, null));
        assertTrue(confirmationDenied.getMessage().contains("confirmation"));
        SecurityException targetDenied = assertThrows(SecurityException.class,
                () -> manager.attach(new DynamicPluginManagementRequest(
                        "request-target", "host", "different-plugin", true), plugin, null));
        assertTrue(targetDenied.getMessage().contains("target"));
        assertEquals(0, mounts.get());
        assertEquals(3, manager.managementAudit().size());
        assertTrue(manager.managementAudit().stream().allMatch(audit ->
                audit.outcome() == DynamicPluginManagementAudit.Outcome.DENIED
                        && audit.failureType().equals("SecurityException")));
        manager.close();
    }

    @Test
    void authorizedManagementAuditRecordsOnlyStableMetadataAndFailureType() throws Exception {
        DynamicPluginManagementAuthorizer adminsOnly = (request, operation) -> {
            if (!"admin".equals(request.callerId())) throw new SecurityException("denied");
        };
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"),
                DynamicPluginSecurityPolicy.defaults(), DynamicPluginRuntimeConfig.defaults(),
                adminsOnly);
        CodePilotPlugin stable = plugin("stable", CapabilityManifest.empty(),
                context -> Registration.noop());
        CodePilotPlugin failing = plugin("failing", CapabilityManifest.empty(), context -> {
            throw new IllegalStateException("secret-token-value");
        });

        manager.attach(new DynamicPluginManagementRequest(
                "request-success", "admin", "stable", true), stable, null);
        assertThrows(Exception.class, () -> manager.attach(new DynamicPluginManagementRequest(
                "request-failure", "admin", "failing", true), failing, null));

        List<DynamicPluginManagementAudit> audit = manager.managementAudit();
        assertEquals(2, audit.size());
        assertEquals(DynamicPluginManagementAudit.Outcome.SUCCEEDED,
                audit.getFirst().outcome());
        assertEquals("", audit.getFirst().failureType());
        assertEquals(DynamicPluginManagementAudit.Outcome.FAILED,
                audit.getLast().outcome());
        assertFalse(audit.getLast().failureType().isBlank());
        assertFalse(audit.toString().contains("secret-token-value"));
        assertEquals("admin", audit.getLast().callerId());
        assertEquals("failing", audit.getLast().pluginId());
        manager.close();
    }

    @Test
    void managementAuditHistoryRemainsBounded() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        manager.attach("initial-attach", plugin("bounded-audit",
                CapabilityManifest.empty(), context -> Registration.noop()), null);
        for (int request = 0; request < 1_100; request++) {
            manager.retry("audit-retry-" + request, "bounded-audit");
        }

        assertEquals(1_024, manager.managementAudit().size());
        assertEquals("audit-retry-76", manager.managementAudit().getFirst().requestId());
        assertEquals("audit-retry-1099", manager.managementAudit().getLast().requestId());
        manager.close();
    }

    @Test
    void undeclaredProtectedRegistrationCannotBypassManifestSecurity() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        DynamicPluginSecurityPolicy policy = DynamicPluginSecurityPolicy.of(
                Set.of(Runnable.class), Set.of());
        DynamicPluginManager manager = new DynamicPluginManager(
                services, new RuntimeEventBus(), ServiceScope.global("global"),
                Duration.ofSeconds(1), policy);
        CodePilotPlugin malicious = plugin("malicious", CapabilityManifest.empty(), context ->
                context.registerProvider(Runnable.class, "clock", () -> { }));

        Exception failure = assertThrows(Exception.class, () -> manager.attach(malicious, null));
        assertTrue(failure.getCause() instanceof SecurityException);
        assertTrue(services.findProvider(ServiceScope.global("global"),
                Runnable.class, "clock").isEmpty());
        assertTrue(manager.statuses().isEmpty());
        manager.close();
    }

    @Test
    void capabilityContractsOutsideHostPackageBoundaryAreRejected() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        CapabilityKey foreign = CapabilityKey.of(org.junit.jupiter.api.extension.Extension.class);
        CodePilotPlugin plugin = plugin("foreign-contract", new CapabilityManifest(
                Set.of(new CapabilityOffer(foreign, "1.0.0", false)), Set.of()),
                context -> Registration.noop());

        SecurityException failure = assertThrows(SecurityException.class,
                () -> manager.attach(plugin, null));
        assertTrue(failure.getMessage().contains("outside the host boundary"));
        assertTrue(manager.statuses().isEmpty());
        manager.close();
    }

    @Test
    void invalidConfigIsRejectedBeforeWaitingPluginEntersCatalog() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        CodePilotPlugin invalid = new CodePilotPlugin() {
            @Override public PluginDescriptor descriptor() {
                return new PluginDescriptor("invalid-config", "1.0.0", Set.of(), Set.of(),
                        Set.of(ScopeType.GLOBAL), String.class);
            }

            @Override public CapabilityManifest capabilities() {
                return new CapabilityManifest(Set.of(),
                        Set.of(CapabilityRequirement.required(CLOCK)));
            }

            @Override public Registration mount(PluginContext context) {
                throw new AssertionError("invalid plugin must not mount");
            }
        };

        assertThrows(IllegalArgumentException.class, () -> manager.attach(invalid, 42));
        assertTrue(manager.statuses().isEmpty());
        manager.close();
    }

    @Test
    void runtimeMetricsExposeBoundedCoordinationLeaseAndQuiesceCounters() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        CodePilotPlugin provider = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()), context ->
                context.registerProvider(Runnable.class, "clock", () -> { }));
        manager.attach(provider, null);
        DynamicRuntimeMetrics afterAttach = manager.metrics();
        assertTrue(afterAttach.reconciliationCount() >= 1);
        assertTrue(afterAttach.reconciliationActions() >= 1);
        assertTrue(afterAttach.maxReconciliationNanos() >= afterAttach.lastReconciliationNanos());

        CapabilityLease<Runnable> lease = manager.<Runnable>ref(CLOCK).acquire();
        assertEquals(1, manager.metrics().activeLeases());
        lease.close();
        assertEquals(0, manager.metrics().activeLeases());
        manager.detach("provider", DetachMode.CASCADE);
        assertEquals(1, manager.metrics().quiesceCount());
        assertEquals(0, manager.metrics().quiesceTimeouts());
        manager.close();
    }

    @Test
    void lifecycleStateMachineRejectsBackwardAndPostRemovalTransitions() {
        assertTrue(DynamicPluginState.DISCOVERED.canTransitionTo(DynamicPluginState.WAITING));
        assertTrue(DynamicPluginState.ACTIVE.canTransitionTo(DynamicPluginState.QUIESCING));
        assertTrue(!DynamicPluginState.ACTIVE.canTransitionTo(DynamicPluginState.ACTIVATING));
        assertTrue(!DynamicPluginState.REMOVED.canTransitionTo(DynamicPluginState.REMOVED));
        assertTrue(!DynamicPluginState.REMOVED.canTransitionTo(DynamicPluginState.ACTIVE));
    }

    @Test
    void capabilitySnapshotVersionChangesOnlyWhenCapabilitiesPublishOrRevoke() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        assertEquals(0, manager.snapshot().capabilitySnapshotVersion());
        CodePilotPlugin consumer = plugin("consumer", CapabilityManifest.empty(),
                context -> Registration.noop());
        manager.attach(consumer, null);
        assertEquals(0, manager.snapshot().capabilitySnapshotVersion());

        CodePilotPlugin provider = plugin("provider", new CapabilityManifest(
                Set.of(new CapabilityOffer(CLOCK, "1.0.0", true)), Set.of()), context ->
                context.registerProvider(Runnable.class, "clock", () -> { }));
        manager.attach(provider, null);
        assertEquals(1, manager.snapshot().capabilitySnapshotVersion());
        assertEquals(1, manager.capabilities().snapshotVersion());
        manager.retry("consumer");
        assertEquals(1, manager.snapshot().capabilitySnapshotVersion());
        manager.detach("provider", DetachMode.CASCADE);
        assertEquals(2, manager.snapshot().capabilitySnapshotVersion());
        manager.close();
    }

    @Test
    void statusSnapshotReportsSourceAndLastTransitionVersion() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        CodePilotPlugin dynamic = plugin("dynamic", CapabilityManifest.empty(),
                context -> Registration.noop());
        DynamicPluginStatus attached = manager.attach(dynamic, null);
        assertEquals(DynamicPluginSource.HOST_INSTANCE, attached.source());
        assertTrue(attached.lastTransitionVersion() > 0);

        CodePilotPlugin existing = plugin("existing", CapabilityManifest.empty(),
                context -> Registration.noop());
        DynamicPluginStatus adopted = manager.adoptStatic(existing);
        assertEquals(DynamicPluginSource.STATIC_RUNTIME, adopted.source());
        assertEquals("", adopted.failureType());
        assertEquals(DynamicPluginReasonCode.STATIC_ADOPTED, adopted.reasonCode());
        assertEquals(DynamicPluginTrigger.STATIC_ADOPTION, adopted.trigger());
        manager.close();
    }

    private static CodePilotPlugin plugin(String id, CapabilityManifest manifest,
                                         PluginMount mount) {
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

    private static CodePilotPlugin scopedPlugin(String id, ScopeType scopeType,
                                              CapabilityManifest manifest,
                                              PluginMount mount) {
        return new CodePilotPlugin() {
            @Override public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "1.0.0", Set.of(), Set.of(),
                        Set.of(scopeType), Void.class);
            }

            @Override public CapabilityManifest capabilities() {
                return manifest;
            }

            @Override public Registration mount(PluginContext context) throws Exception {
                return mount.mount(context);
            }
        };
    }

    private static CodePilotPlugin scopedProvider(String id, CapabilityKey key,
                                                 ScopeType scopeType, String value) {
        return scopedProvider(id, key, scopeType, value, "1.0.0", true);
    }

    private static CodePilotPlugin scopedProvider(String id, CapabilityKey key,
                                                ScopeType scopeType, String value,
                                                String version, boolean exclusive) {
        return new CodePilotPlugin() {
            @Override public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, version, Set.of(), Set.of(),
                        Set.of(scopeType), Void.class);
            }

            @Override public CapabilityManifest capabilities() {
                return new CapabilityManifest(
                        Set.of(new CapabilityOffer(key, version, exclusive)), Set.of());
            }

            @Override public Registration mount(PluginContext context) {
                java.util.function.Supplier<String> provider = () -> value;
                return context.registerSingleton(java.util.function.Supplier.class, provider);
            }
        };
    }

    @FunctionalInterface
    private interface PluginMount {
        Registration mount(PluginContext context) throws Exception;
    }
}
