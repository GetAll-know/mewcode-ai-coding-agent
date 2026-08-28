package com.codepilot.memory.v2.evaluation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemoryV2EvaluationTest {
    @Test void sharedFixtureCoversRequiredScenariosAndV2PassesDeterministicGates() throws Exception {
        var result = MemoryV2Evaluation.run();
        assertEquals("memory-eval-fixture-v2", result.fixtureVersion());
        var v2 = result.modes().stream().filter(mode -> mode.mode() == MemoryV2Evaluation.Mode.V2)
                .findFirst().orElseThrow();
        assertEquals(v2.total(), v2.passed());
        assertEquals(0, v2.negativeTransfers());
        assertTrue(v2.scenarios().stream().anyMatch(value -> value.category().equals("ORIGINAL_PRIORITY")));
        assertTrue(v2.scenarios().stream().anyMatch(value -> value.category().equals("RECOVERY")));
        assertTrue(v2.scenarios().stream().anyMatch(value -> value.category().equals("CORRECTION")));
        assertTrue(v2.scenarios().stream().anyMatch(value -> value.category().equals("CROSS_SESSION_PREFERENCE")));
        assertTrue(v2.scenarios().stream().anyMatch(value -> value.category().equals("PROJECT_ISOLATION")));
        assertTrue(v2.scenarios().stream().anyMatch(value -> value.category().equals("NEGATIVE_TRANSFER")));
    }
}
