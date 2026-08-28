package com.codepilot.runtime.plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Closes child registrations exactly once in reverse registration order. */
public final class CompositeRegistration implements Registration {
    private final List<Registration> registrations = new ArrayList<>();
    private final AtomicBoolean closed = new AtomicBoolean();

    public synchronized <T extends Registration> T add(T registration) {
        if (registration == null) return null;
        if (closed.get()) {
            closeLateRegistration(registration);
            throw new IllegalStateException("registration group is already closed");
        }
        registrations.add(registration);
        return registration;
    }

    public synchronized int size() {
        return registrations.size();
    }

    @Override
    public void close() throws Exception {
        if (!closed.compareAndSet(false, true)) return;
        List<Registration> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(registrations);
            registrations.clear();
        }
        Exception failure = null;
        for (int index = snapshot.size() - 1; index >= 0; index--) {
            try {
                snapshot.get(index).close();
            } catch (Exception e) {
                if (failure == null) failure = e;
                else failure.addSuppressed(e);
            }
        }
        if (failure != null) throw failure;
    }

    private static void closeLateRegistration(Registration registration) {
        try {
            registration.close();
        } catch (Exception e) {
            throw new IllegalStateException("failed to close late registration", e);
        }
    }
}
