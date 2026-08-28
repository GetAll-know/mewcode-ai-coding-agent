package com.codepilot.runtime.spi;

import com.codepilot.evolution.job.DistillationWorkerControl;
import com.codepilot.runtime.plugin.RuntimeEventBus;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class HealthCheckContractTest {
    @Test
    void eventBusReportsFailureTypeWithoutLeakingExceptionMessage() {
        var bus = new RuntimeEventBus();
        bus.subscribe(String.class, ignored -> {
            throw new IllegalStateException("api-key=must-not-leak");
        });

        bus.publish("event containing private input");

        var snapshot = bus.healthSnapshot();
        assertEquals(HealthSnapshot.Status.DEGRADED, snapshot.status());
        assertEquals("IllegalStateException", snapshot.failureType());
        assertFalse(snapshot.toString().contains("must-not-leak"));
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.metrics().put("unexpected", 1L));
    }

    @Test
    void workerUsesTheCommonContractAndSanitizesFailureDetails() {
        var control = new DistillationWorkerControl(true, 1);
        setWorkerFailure(control, "token=must-not-leak");

        HealthCheck check = control;
        var snapshot = check.healthSnapshot();

        assertEquals("distillation-worker", check.id());
        assertEquals(HealthSnapshot.Status.DOWN, snapshot.status());
        assertEquals("RuntimeFailure", snapshot.failureType());
        assertFalse(snapshot.toString().contains("must-not-leak"));
    }

    @Test
    void snapshotRejectsFreeFormFailureDetailsAndMetricNames() {
        assertThrows(IllegalArgumentException.class,
                () -> new HealthSnapshot("component", HealthSnapshot.Status.DOWN,
                        "IllegalStateException: secret", Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new HealthSnapshot("component", HealthSnapshot.Status.UP,
                        "", Map.of("secret value", 1L)));
    }

    private static void setWorkerFailure(DistillationWorkerControl control, String value) {
        try {
            var method = DistillationWorkerControl.class.getDeclaredMethod("failure", String.class);
            method.setAccessible(true);
            method.invoke(control, value);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }
}
