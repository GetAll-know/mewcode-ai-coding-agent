package com.codepilot.evolution;

import com.codepilot.evolution.job.EvolutionJob;
import com.codepilot.evolution.job.EvolutionJobStatus;
import com.codepilot.evolution.job.EvolutionWorker;
import com.codepilot.evolution.job.EvolutionJobStore;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SkillEvolutionConfigTest {
    @TempDir Path tempDir;
    @Test
    void defaultsAreFullyDisabledAndThresholdsValidate() throws Exception {
        var defaults = SkillEvolutionConfig.defaults();
        assertFalse(defaults.enabled());
        assertFalse(defaults.autoGenerate());
        assertFalse(defaults.autoCanary());
        AtomicInteger work = new AtomicInteger();
        EvolutionWorker.start(defaults, work::incrementAndGet).close();
        assertEquals(0, work.get());
        assertThrows(IllegalArgumentException.class,
                () -> new SkillEvolutionConfig(false, true, false, false, 1, 7, 10, 0.2));
        assertThrows(IllegalArgumentException.class,
                () -> new SkillEvolutionConfig(true, false, false, false, 1, 7, 10, 1.1));
    }

    @Test
    void retryStateMachineAndRuntimeOwnedWorkerAreDeterministic() throws Exception {
        var job = new EvolutionJob("job", 1);
        job.start();
        job.fail(new IllegalStateException("first"));
        assertEquals(EvolutionJobStatus.RETRY_WAIT, job.status());
        job.start();
        job.fail(new IllegalStateException("second"));
        assertEquals(EvolutionJobStatus.FAILED, job.status());

        var latch = new CountDownLatch(1);
        var enabled = new SkillEvolutionConfig(true, false, false, false, 1, 7, 10, 0.2);
        var registration = EvolutionWorker.start(enabled, () -> {
            latch.countDown();
            try { Thread.sleep(10_000); } catch (InterruptedException ignored) { }
        });
        assertTrue(latch.await(1, TimeUnit.SECONDS));
        registration.close();
    }

    @Test
    void persistedQueueResumesCrashedRunningJobWithoutDuplicatingCompletedWork() throws Exception {
        Path path = tempDir.resolve("jobs.jsonl");
        var store = new EvolutionJobStore(path);
        var running = new EvolutionJob("running", 2); running.start(); store.save(running);
        var completed = new EvolutionJob("completed", 2); completed.start(); completed.succeed(); store.save(completed);
        var resumed = new EvolutionJobStore(path).resumable();
        assertEquals(1, resumed.size());
        assertEquals("running", resumed.getFirst().id());
        assertEquals(EvolutionJobStatus.RETRY_WAIT, resumed.getFirst().status());
        assertEquals(1, resumed.getFirst().attempts());
    }
}
