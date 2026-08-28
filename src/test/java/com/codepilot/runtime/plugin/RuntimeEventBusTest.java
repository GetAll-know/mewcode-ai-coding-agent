package com.codepilot.runtime.plugin;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RuntimeEventBusTest {
    @Test
    void failingSubscriberDoesNotBreakPublisherOrLaterSubscribersAndIsVisibleInHealth() {
        var bus = new RuntimeEventBus();
        var delivered = new AtomicInteger();
        bus.subscribe(String.class, ignored -> { throw new IllegalStateException("token=must-not-leak"); });
        bus.subscribe(String.class, ignored -> delivered.incrementAndGet());

        bus.publish("event");

        assertEquals(1, delivered.get());
        assertEquals(1, bus.health().deliveryFailures());
        assertEquals("IllegalStateException", bus.health().lastFailureType());
    }
}
