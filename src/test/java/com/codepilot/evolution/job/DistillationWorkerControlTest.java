package com.codepilot.evolution.job;

import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.runtime.plugin.PluginManager;
import com.codepilot.runtime.plugin.RuntimeEventBus;
import com.codepilot.runtime.plugin.ServiceRegistry;
import com.codepilot.runtime.plugin.ServiceScope;
import com.codepilot.session.event.SessionEnded;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class DistillationWorkerControlTest {
    @TempDir Path tempDir;

    @Test
    void pauseLeavesJobPersistedAndResumeProcessesIt() throws Exception {
        var config = new SkillEvolutionConfig(true, false, false, false, 1, 1, 1, .2);
        var jobs = new DistillationJobStore(tempDir.resolve("jobs.jsonl"));
        var processed = new AtomicInteger();
        var completed = new CountDownLatch(1);
        var coordinator = new DistillationCoordinatorPlugin(config, jobs, null, job -> {
            processed.incrementAndGet();
            completed.countDown();
        });
        var services = new ServiceRegistry();
        var scope = ServiceScope.global("worker-control-test");
        var bus = new RuntimeEventBus();
        var evolutionEvents = new CopyOnWriteArrayList<com.codepilot.telemetry.EvolutionRuntimeEvent>();
        bus.subscribe(com.codepilot.telemetry.EvolutionRuntimeEvent.class, evolutionEvents::add);
        var manager = new PluginManager(services, bus, scope);
        try {
            manager.mountAll(List.of(coordinator));
            var control = services.findSingleton(scope, DistillationWorkerControl.class).orElseThrow();
            control.pause();
            coordinator.enqueue(new SessionEnded("session-a", "completed", System.currentTimeMillis()));
            Thread.sleep(250);
            assertEquals(0, processed.get());
            assertEquals(DistillationJobStatus.PENDING, jobs.statuses().getFirst().status());
            assertTrue(control.health().paused());

            control.resume();
            assertTrue(completed.await(2, TimeUnit.SECONDS));
            awaitSucceeded(jobs);
            assertEquals(1, processed.get());
            assertFalse(control.health().paused());
            assertEquals(1, control.health().liveWorkers());
            assertTrue(evolutionEvents.stream().anyMatch(event -> "queue".equals(event.phase())
                    && "enqueued".equals(event.status())));
            assertTrue(evolutionEvents.stream().anyMatch(event -> "job".equals(event.phase())
                    && "claimed".equals(event.status())));
            assertTrue(evolutionEvents.stream().anyMatch(event -> "job".equals(event.phase())
                    && "succeeded".equals(event.status())));
        } finally {
            manager.close();
        }
    }

    @Test
    void disabledConfigurationRegistersHealthWithoutStartingWorkersOrCreatingJobs() throws Exception {
        var jobs = new DistillationJobStore(tempDir.resolve("disabled.jsonl"));
        var coordinator = new DistillationCoordinatorPlugin(SkillEvolutionConfig.defaults(), jobs, null, null);
        var services = new ServiceRegistry();
        var scope = ServiceScope.global("disabled-test");
        var manager = new PluginManager(services, new RuntimeEventBus(), scope);
        try {
            manager.mountAll(List.of(coordinator));
            var health = services.findSingleton(scope, DistillationWorkerControl.class).orElseThrow().health();
            assertFalse(health.enabled());
            assertEquals(0, health.liveWorkers());
            assertNull(coordinator.enqueue(new SessionEnded("session-a", "completed", 1)));
            assertTrue(jobs.statuses().isEmpty());
        } finally {
            manager.close();
        }
    }

    @Test
    void userOrProjectOptOutStartsNoWorkersAndCreatesNoJobs() throws Exception {
        var config = new SkillEvolutionConfig(true, true, true, false, 1, 1, 1, .2,
                1, java.time.Duration.ofMillis(10), 30, 1, java.time.Duration.ofDays(1),
                true, false);
        var jobs = new DistillationJobStore(tempDir.resolve("opted-out.jsonl"));
        var coordinator = new DistillationCoordinatorPlugin(config, jobs, null, null);
        var services = new ServiceRegistry();
        var scope = ServiceScope.global("opted-out-test");
        var manager = new PluginManager(services, new RuntimeEventBus(), scope);
        try {
            manager.mountAll(List.of(coordinator));
            var health = services.findSingleton(scope, DistillationWorkerControl.class).orElseThrow().health();
            assertFalse(health.enabled());
            assertEquals(0, health.liveWorkers());
            assertNull(coordinator.enqueue(new SessionEnded("session-a", "completed", 1)));
            assertTrue(jobs.statuses().isEmpty());
        } finally {
            manager.close();
        }
    }

    @Test
    void shutdownTimeoutDoesNotBlockForeverWhenProcessorIgnoresInterrupt() throws Exception {
        var config = new SkillEvolutionConfig(true, false, false, false, 1, 1, 1, .2);
        var jobs = new DistillationJobStore(tempDir.resolve("shutdown-timeout.jsonl"));
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var coordinator = new DistillationCoordinatorPlugin(config, jobs, null, job -> {
            started.countDown();
            try {
                while (release.getCount() > 0) {
                    try { release.await(20, TimeUnit.MILLISECONDS); }
                    catch (InterruptedException ignored) { }
                }
            } finally {
                finished.countDown();
            }
        }, "pipeline-v1", "policy-v1", null, null, "default", java.time.Duration.ofMillis(50));
        var manager = new PluginManager(new ServiceRegistry(), new RuntimeEventBus(),
                ServiceScope.global("shutdown-timeout"));
        manager.mountAll(List.of(coordinator));
        coordinator.enqueue(new SessionEnded("session-timeout", "completed", 1));
        assertTrue(started.await(2, TimeUnit.SECONDS));

        long before = System.nanoTime();
        try {
            assertThrows(IllegalStateException.class, manager::close);
            assertTrue(System.nanoTime() - before < TimeUnit.SECONDS.toNanos(1));
        } finally {
            release.countDown();
            assertTrue(finished.await(2, TimeUnit.SECONDS));
            awaitNoWorkers(coordinator.control());
        }
    }

    private static void awaitNoWorkers(DistillationWorkerControl control) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            if (control.health().liveWorkers() == 0) return;
            Thread.sleep(10);
        }
        fail("distillation worker did not exit after processor release");
    }

    private static void awaitSucceeded(DistillationJobStore jobs) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            if (jobs.statuses().getFirst().status() == DistillationJobStatus.SUCCEEDED) return;
            Thread.sleep(20);
        }
        fail("job did not reach SUCCEEDED");
    }
}
