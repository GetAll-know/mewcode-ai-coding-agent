package com.codepilot.memory.v2;

import com.codepilot.memory.v2.api.*;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MemoryContractTest {
    @Test void defaultsKeepFixedContextWithinTheHardLimit() {
        var config = MemoryConfig.defaults();
        assertEquals(2_200, config.recalledContextTokens());
        assertTrue(config.fixedContextTokens() <= config.maxInjectedTokens());
    }

    @Test void longTermRecordsRejectSecretContentAndSessionScopeDoesNotExist() {
        var evidence = new EvidenceRef("e-1", "s-1", List.of(1L), "USER", "p1", "",
                "hash", EvidenceStatus.ACTIVE);
        assertThrows(IllegalArgumentException.class, () -> new MemoryRecord(UUID.randomUUID(), 1,
                MemoryScope.USER, "profile/default", MemoryType.PREFERENCE, MemoryStatus.ACTIVE,
                "title", "claim", "key", 1, 1, Instant.now(), null, Instant.now(),
                Instant.now(), null, 0, List.of(evidence), List.of(), Sensitivity.SECRET,
                "hash", Map.of()));
        assertArrayEquals(new MemoryScope[]{MemoryScope.USER, MemoryScope.PROJECT}, MemoryScope.values());
    }
}
