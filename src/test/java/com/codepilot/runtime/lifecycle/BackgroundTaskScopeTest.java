package com.codepilot.runtime.lifecycle;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackgroundTaskScopeTest {
    @Test
    void completedTasksLeaveScopeAndClosedScopeRejectsNewWork() throws Exception {
        var scope = new BackgroundTaskScope(Duration.ofSeconds(1));
        Thread task = scope.start("short-task", () -> { });
        task.join();
        assertEquals(0, scope.activeCount());
        scope.close();
        scope.close();
        assertThrows(IllegalStateException.class,
                () -> scope.start("late-task", () -> { }));
    }

    @Test
    void closeInterruptsBlockingTaskWithinBound() throws Exception {
        var scope = new BackgroundTaskScope(Duration.ofMillis(500));
        var started = new CountDownLatch(1);
        var interrupted = new AtomicBoolean();
        Thread task = scope.start("blocking-task", () -> {
            started.countDown();
            try { new CountDownLatch(1).await(); }
            catch (InterruptedException expected) {
                interrupted.set(true);
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(started.await(1, TimeUnit.SECONDS));

        long before = System.nanoTime();
        scope.close();
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before);

        assertTrue(interrupted.get());
        assertFalse(task.isAlive());
        assertTrue(elapsedMillis < 500);
        assertEquals(0, scope.activeCount());
    }
}
