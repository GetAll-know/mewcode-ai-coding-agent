package com.codepilot.runtime.plugin;

import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DynamicPluginStressTest {

    @Test
    void closeCancelsRetryTimerAndTerminatesItsDaemonThread() throws Exception {
        Set<Thread> existingRetryThreads = retryThreads();
        DynamicPluginRetryPolicy retryPolicy = new DynamicPluginRetryPolicy(
                3, Duration.ofSeconds(30), Duration.ofSeconds(30), Duration.ofMinutes(2));
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"),
                Duration.ofSeconds(1), retryPolicy);
        CodePilotPlugin retrying = new CodePilotPlugin() {
            @Override public PluginDescriptor descriptor() {
                return PluginDescriptor.of("retry-thread", "1.0.0");
            }

            @Override public CapabilityManifest capabilities() {
                return CapabilityManifest.empty();
            }

            @Override public Registration mount(PluginContext context) throws Exception {
                throw new RetryablePluginException("wait for retry");
            }
        };
        try {
            org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                    () -> manager.attach(retrying, null));
            Set<Thread> created = awaitNewRetryThreads(existingRetryThreads);
            assertEquals(1, created.size());
            assertTrue(created.stream().allMatch(Thread::isDaemon));

            manager.close();

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (created.stream().anyMatch(Thread::isAlive) && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(created.stream().noneMatch(Thread::isAlive));
        } finally {
            manager.close();
        }
    }

    @Test
    void repeatedAttachDetachDoesNotGrowRegistrationsOrCatalog() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        RuntimeEventBus events = new RuntimeEventBus();
        DynamicPluginManager manager = new DynamicPluginManager(
                services, events, ServiceScope.global("global"));
        CodePilotPlugin plugin = provider("repeat", "repeat");

        for (int iteration = 0; iteration < 1_000; iteration++) {
            manager.attach(plugin, null);
            manager.detach("repeat", DetachMode.CASCADE);
            assertEquals(0, services.layerCount());
        }

        assertTrue(manager.statuses().isEmpty());
        assertTrue(manager.activePluginIds().isEmpty());
        assertEquals(0, events.listenerCount());
        assertEquals(1_000, manager.metrics().quiesceCount());
        manager.close();
    }

    @Test
    void repeatedAttachDetachDoesNotRetainRemovedPluginInstances() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        List<WeakReference<CodePilotPlugin>> references = attachAndDetachEphemeralPlugins(
                manager, 1_000);

        int collected = awaitCollection(references, 999);

        assertTrue(collected >= 999,
                "removed plugin instances retained: " + (references.size() - collected));
        assertTrue(manager.statuses().isEmpty());
        manager.close();
    }

    @Test
    void concurrentManagementRequestsRemainSerializedAndLeakFree() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        DynamicPluginManager manager = new DynamicPluginManager(
                services, new RuntimeEventBus(), ServiceScope.global("global"));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = java.util.stream.IntStream.range(0, 100)
                    .mapToObj(index -> executor.submit(() -> {
                        String id = "plugin-" + index;
                        manager.attach("attach-" + index, provider(id, id), null);
                        manager.replace("replace-" + index, id, provider(id, id), null);
                        manager.retry("retry-" + index, id);
                        manager.detach("detach-" + index, id, DetachMode.CASCADE);
                        return null;
                    })).toList();
            for (var task : tasks) task.get(10, TimeUnit.SECONDS);
        }

        assertTrue(manager.statuses().isEmpty());
        assertTrue(manager.activePluginIds().isEmpty());
        assertEquals(0, services.layerCount());
        assertEquals(0, manager.metrics().activeLeases());
        manager.close();
    }

    @Test
    void idempotencyHistoryRemainsBounded() throws Exception {
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), new RuntimeEventBus(), ServiceScope.global("global"));
        manager.attach("attach", provider("provider", "provider"), null);
        for (int request = 0; request < 2_000; request++) {
            manager.retry("retry-" + request, "provider");
        }
        assertEquals(1_024, manager.requestHistorySize());
        manager.detach("detach", "provider", DetachMode.CASCADE);
        assertEquals(1_024, manager.requestHistorySize());
        manager.close();
    }

    @Test
    void lifecycleCallbackChainStopsAtTheManagementQueueLimit() throws Exception {
        RuntimeEventBus events = new RuntimeEventBus();
        DynamicPluginManager manager = new DynamicPluginManager(
                new ServiceRegistry(), events, ServiceScope.global("global"));
        AtomicInteger next = new AtomicInteger();
        events.subscribe(DynamicPluginManager.DynamicPluginLifecycleEvent.class, event -> {
            if (event.state() != DynamicPluginState.DISCOVERED) return;
            int sequence = next.incrementAndGet();
            try {
                manager.attach(emptyPlugin("queued-" + sequence), null);
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });

        manager.attach(emptyPlugin("root"), null);

        assertEquals(1_025, manager.statuses().size());
        assertEquals(1_025, manager.metrics().queuedManagementOperations());
        assertEquals(1, manager.metrics().queuedManagementFailures());
        assertTrue(manager.snapshot().stable());
        assertFalse(manager.statuses().containsKey("queued-1025"));
        assertEquals(0, events.health().deliveryFailures());
        manager.close();
    }

    @Test
    void concurrentCloseAndManagementRequestsFinishWithoutResourceLeaks() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        DynamicPluginManager manager = new DynamicPluginManager(
                services, new RuntimeEventBus(), ServiceScope.global("global"));
        CountDownLatch mounting = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CodePilotPlugin slow = new CodePilotPlugin() {
            @Override public PluginDescriptor descriptor() {
                return PluginDescriptor.of("slow", "1.0.0");
            }

            @Override public CapabilityManifest capabilities() {
                return CapabilityManifest.empty();
            }

            @Override public Registration mount(PluginContext context) throws Exception {
                mounting.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return Registration.noop();
            }
        };

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var slowAttach = executor.submit(() -> manager.attach(slow, null));
            assertTrue(mounting.await(2, TimeUnit.SECONDS));
            var close = executor.submit(() -> {
                manager.close();
                return null;
            });
            var competing = java.util.stream.IntStream.range(0, 50)
                    .mapToObj(index -> executor.submit(() -> {
                        try {
                            manager.attach(provider("late-" + index, "late-" + index), null);
                        } catch (IllegalStateException expectedAfterClose) {
                            return false;
                        }
                        return true;
                    })).toList();
            release.countDown();
            slowAttach.get(10, TimeUnit.SECONDS);
            close.get(10, TimeUnit.SECONDS);
            for (var request : competing) request.get(10, TimeUnit.SECONDS);
        }

        assertTrue(manager.statuses().isEmpty());
        assertEquals(0, services.layerCount());
        assertEquals(0, manager.metrics().activeLeases());
    }

    @Test
    void concurrentParentAndChildCloseDoesNotDeadlockOrLeakScopeServices() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        ServiceScope global = ServiceScope.global("global");
        ServiceScope profile = global.child("profile", ScopeType.PROFILE);
        DynamicPluginManager parent = new DynamicPluginManager(
                services, new RuntimeEventBus(), profile);
        var children = java.util.stream.IntStream.range(0, 50).mapToObj(index -> {
            ServiceScope agent = profile.child("agent-" + index, ScopeType.AGENT);
            DynamicPluginManager child = parent.createChild(agent);
            try {
                child.attach(provider("provider-" + index, "provider-" + index,
                        ScopeType.AGENT), null);
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
            return child;
        }).toList();

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var parentClose = executor.submit(() -> {
                parent.close();
                return null;
            });
            var childCloses = children.stream().map(child -> executor.submit(() -> {
                child.close();
                return null;
            })).toList();
            parentClose.get(10, TimeUnit.SECONDS);
            for (var close : childCloses) close.get(10, TimeUnit.SECONDS);
        }

        assertEquals(0, services.layerCount());
    }

    private static CodePilotPlugin provider(String id, String qualifier) {
        return provider(id, qualifier, ScopeType.GLOBAL);
    }

    private static List<WeakReference<CodePilotPlugin>> attachAndDetachEphemeralPlugins(
            DynamicPluginManager manager, int count) throws Exception {
        var references = new ArrayList<WeakReference<CodePilotPlugin>>(count);
        for (int index = 0; index < count; index++) {
            CodePilotPlugin plugin = provider("ephemeral-" + index, "ephemeral-" + index);
            references.add(new WeakReference<>(plugin));
            manager.attach(plugin, null);
            manager.detach(plugin.descriptor().id(), DetachMode.CASCADE);
        }
        return List.copyOf(references);
    }

    private static int awaitCollection(
            List<WeakReference<CodePilotPlugin>> references, int expected) throws Exception {
        int collected = 0;
        for (int attempt = 0; attempt < 50 && collected < expected; attempt++) {
            System.gc();
            byte[] pressure = new byte[4 * 1_024 * 1_024];
            pressure[0] = (byte) attempt;
            Thread.sleep(10);
            collected = (int) references.stream().filter(reference -> reference.get() == null)
                    .count();
        }
        return collected;
    }

    private static CodePilotPlugin provider(String id, String qualifier, ScopeType scopeType) {
        CapabilityKey key = new CapabilityKey(Runnable.class, qualifier);
        return new CodePilotPlugin() {
            @Override public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "1.0.0", Set.of(), Set.of(),
                        Set.of(scopeType), Void.class);
            }

            @Override public CapabilityManifest capabilities() {
                return new CapabilityManifest(
                        Set.of(new CapabilityOffer(key, "1.0.0", false)), Set.of());
            }

            @Override public Registration mount(PluginContext context) {
                return context.registerProvider(Runnable.class, qualifier, () -> { });
            }
        };
    }

    private static CodePilotPlugin emptyPlugin(String id) {
        return new CodePilotPlugin() {
            @Override public PluginDescriptor descriptor() {
                return PluginDescriptor.of(id, "1.0.0");
            }

            @Override public CapabilityManifest capabilities() {
                return CapabilityManifest.empty();
            }

            @Override public Registration mount(PluginContext context) {
                return Registration.noop();
            }
        };
    }

    private static Set<Thread> retryThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().startsWith("dynamic-plugin-retry-"))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static Set<Thread> awaitNewRetryThreads(Set<Thread> existing) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        Set<Thread> created;
        do {
            created = retryThreads().stream().filter(thread -> !existing.contains(thread))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            if (!created.isEmpty()) return created;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        return created;
    }
}
