package com.codepilot.runtime.lifecycle;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Owns short-lived virtual threads and provides bounded cooperative shutdown. */
public final class BackgroundTaskScope implements AutoCloseable {
    private final Set<Thread> threads = ConcurrentHashMap.newKeySet();
    private final Duration closeTimeout;
    private volatile boolean closed;

    public BackgroundTaskScope(Duration closeTimeout) {
        if (closeTimeout == null || closeTimeout.isZero() || closeTimeout.isNegative()) {
            throw new IllegalArgumentException("close timeout must be positive");
        }
        this.closeTimeout = closeTimeout;
    }

    public synchronized Thread start(String name, Runnable task) {
        if (closed) throw new IllegalStateException("background task scope is closed");
        if (task == null) throw new IllegalArgumentException("background task is required");
        Thread thread = Thread.ofVirtual().name(name == null ? "background-task" : name)
                .unstarted(() -> {
                    try { task.run(); }
                    finally { threads.remove(Thread.currentThread()); }
                });
        threads.add(thread);
        thread.start();
        return thread;
    }

    public int activeCount() { return threads.size(); }

    @Override
    public synchronized void close() throws InterruptedException {
        if (closed) return;
        closed = true;
        List<Thread> snapshot = List.copyOf(threads);
        snapshot.forEach(Thread::interrupt);
        long deadline = System.nanoTime() + closeTimeout.toNanos();
        for (Thread thread : snapshot) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) break;
            thread.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining)));
        }
        threads.removeIf(thread -> !thread.isAlive());
    }
}
