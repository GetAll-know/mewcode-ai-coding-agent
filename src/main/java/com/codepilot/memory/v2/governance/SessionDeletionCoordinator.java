package com.codepilot.memory.v2.governance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.codepilot.memory.v2.api.EvidenceStatus;
import com.codepilot.memory.v2.api.MemoryRecord;
import com.codepilot.memory.v2.model.MemoryEventTypes;
import com.codepilot.memory.v2.store.JsonlMemoryStore;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Persists the tombstone first, then removes only evidence owned by that Session. */
public final class SessionDeletionCoordinator {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final SessionTombstoneStore tombstones;
    private final JsonlMemoryStore memories;

    public SessionDeletionCoordinator(SessionTombstoneStore tombstones, JsonlMemoryStore memories) {
        this.tombstones = java.util.Objects.requireNonNull(tombstones, "tombstones");
        this.memories = java.util.Objects.requireNonNull(memories, "memories");
    }

    public DeletionResult delete(String sessionId, String actor, String reason) throws Exception {
        SessionTombstoneStore.Tombstone tombstone = tombstones.markDeleted(sessionId, actor, reason,
                memories.lastSequence());
        String safeReason = com.codepilot.security.SensitiveText.redact(reason == null ? "" : reason).text();
        ArrayList<String> removed = new ArrayList<>();
        for (MemoryRecord memory : memories.allCurrentBeforeTombstones()) {
            for (var evidence : memory.evidenceSet()) {
                if (!evidence.sessionId().equals(sessionId) || evidence.status() == EvidenceStatus.REMOVED) continue;
                ObjectNode payload = MAPPER.createObjectNode(); payload.put("memoryId", memory.id().toString());
                payload.put("evidenceId", evidence.evidenceId()); payload.put("sessionId", sessionId);
                payload.put("tombstoneId", tombstone.tombstoneId()); payload.put("commitSequence", tombstone.commitSequence());
                payload.put("reason", safeReason);
                var result = memories.appendEventGuarded("session-delete:" + tombstone.tombstoneId() + ":" + evidence.evidenceId(),
                        MemoryEventTypes.EVIDENCE_REMOVED, false, payload, Instant.now(),
                        () -> tombstones.contains(sessionId));
                if (!result.duplicate()) removed.add(evidence.evidenceId());
            }
        }
        return new DeletionResult(tombstone, removed);
    }

    public record DeletionResult(SessionTombstoneStore.Tombstone tombstone, List<String> removedEvidenceIds) {
        public DeletionResult { removedEvidenceIds = List.copyOf(removedEvidenceIds); }
    }
}
