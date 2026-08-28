package com.codepilot.evolution.job;

import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.runtime.plugin.Registration;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** Runtime-owned worker; disabled configuration creates no thread and no side effects. */
public final class EvolutionWorker {
    private EvolutionWorker() { }

    public static Registration start(SkillEvolutionConfig config, Runnable work) {
        if (config == null || !config.enabled()) return Registration.noop();
        if (work == null) throw new IllegalArgumentException("evolution work is required");
        Thread thread = Thread.ofVirtual().name("skill-evolution-worker").start(work);
        return Registration.once(() -> {
            thread.interrupt();
            thread.join(5_000);
            if (thread.isAlive()) throw new IllegalStateException("evolution worker did not stop");
        });
    }

    /** Starts a durable queue worker. Claiming is lease based, so a crashed worker is recoverable. */
    public static Registration start(SkillEvolutionConfig config, DistillationJobStore store,
                                     DistillationCoordinatorPlugin.JobProcessor processor) {
        if (config == null || !config.enabled()) return Registration.noop();
        Objects.requireNonNull(store, "store");
        Objects.requireNonNull(processor, "processor");
        AtomicBoolean stopping = new AtomicBoolean();
        var threads = new java.util.ArrayList<Thread>();
        for (int i = 0; i < config.workerCount(); i++) {
            threads.add(Thread.ofVirtual().name("skill-evolution-worker-" + i).start(() -> {
                while (!stopping.get() && !Thread.currentThread().isInterrupted()) {
                    try {
                        var claim = store.claim(Duration.ofMinutes(2));
                        if (claim.isEmpty()) { Thread.sleep(100); continue; }
                        try { processor.process(claim.get()); store.complete(claim.get().id()); }
                        catch (Exception failure) { store.fail(claim.get().id(), message(failure), config.retryBackoff()); }
                    } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                      catch (Exception ignored) { Thread.yield(); }
                }
            }));
        }
        return Registration.once(() -> {
            stopping.set(true);
            threads.forEach(Thread::interrupt);
            for (Thread thread : threads) thread.join(5_000);
            for (Thread thread : threads) if (thread.isAlive()) throw new IllegalStateException("evolution worker did not stop");
        });
    }

    private static String message(Throwable failure) {
        return com.codepilot.security.SensitiveText.error(failure);
    }
}
