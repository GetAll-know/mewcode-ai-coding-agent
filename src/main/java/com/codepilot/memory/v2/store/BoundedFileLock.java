package com.codepilot.memory.v2.store;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** Process-local serialization plus an operating-system lock with a bounded wait. */
public final class BoundedFileLock {
    private static final ConcurrentHashMap<Path, ReentrantLock> LOCAL_LOCKS = new ConcurrentHashMap<>();

    private BoundedFileLock() {}

    public static <T> T execute(Path lockPath, Duration timeout, CheckedSupplier<T> action) throws Exception {
        Path key = lockPath.toAbsolutePath().normalize();
        ReentrantLock local = LOCAL_LOCKS.computeIfAbsent(key, ignored -> new ReentrantLock());
        if (!local.tryLock(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            throw new IOException("timed out waiting for memory process lock: " + lockPath);
        }
        try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            long deadline = System.nanoTime() + timeout.toNanos();
            FileLock lock = null;
            while (lock == null && System.nanoTime() < deadline) {
                try { lock = channel.tryLock(); } catch (OverlappingFileLockException ignored) { }
                if (lock == null) Thread.sleep(Math.min(25, Math.max(1,
                        TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()))));
            }
            if (lock == null) throw new IOException("timed out waiting for memory file lock: " + lockPath);
            FileLock acquired = lock;
            try (acquired) {
                String owner = "pid=" + ProcessHandle.current().pid() + ",acquiredAt=" + Instant.now() + "\n";
                channel.truncate(0); channel.position(0);
                channel.write(ByteBuffer.wrap(owner.getBytes(StandardCharsets.UTF_8))); channel.force(true);
                return action.get();
            }
        } finally {
            local.unlock();
        }
    }

    @FunctionalInterface public interface CheckedSupplier<T> { T get() throws Exception; }
}
