package com.codepilot.runtime.plugin;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegistrationTest {

    @Test
    void compositeClosesInReverseOrderAndIsIdempotent() throws Exception {
        List<String> order = new ArrayList<>();
        CompositeRegistration composite = new CompositeRegistration();
        composite.add(Registration.once(() -> order.add("first")));
        composite.add(Registration.once(() -> order.add("second")));

        composite.close();
        composite.close();

        assertEquals(List.of("second", "first"), order);
    }

    @Test
    void concurrentCloseReleasesExactlyOnce() throws Exception {
        AtomicInteger releases = new AtomicInteger();
        Registration registration = Registration.once(releases::incrementAndGet);
        int callers = 24;
        CountDownLatch ready = new CountDownLatch(callers);
        CountDownLatch start = new CountDownLatch(1);
        var failures = Collections.synchronizedList(new ArrayList<Throwable>());
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < callers; index++) {
                executor.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        registration.close();
                    } catch (Throwable failure) {
                        failures.add(failure);
                    }
                });
            }
            assertTrue(ready.await(2, TimeUnit.SECONDS));
            start.countDown();
        }

        assertTrue(failures.isEmpty());
        assertEquals(1, releases.get());
    }
}
