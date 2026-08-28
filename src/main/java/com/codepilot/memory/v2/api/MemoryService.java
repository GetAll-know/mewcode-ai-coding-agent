package com.codepilot.memory.v2.api;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public interface MemoryService {
    MemoryContext prepareTurn(MemoryQuery query) throws Exception;
    WriteResult remember(RememberCommand command) throws Exception;
    WriteResult confirm(ConfirmCommand command) throws Exception;
    WriteResult correct(CorrectCommand command) throws Exception;
    WriteResult retract(RetractCommand command) throws Exception;
    void feedback(RecallFeedback feedback) throws Exception;
    MemoryPage inspect(MemoryFilter filter) throws Exception;

    record RememberCommand(String idempotencyKey, MemoryScope scope, String scopeKey,
                           MemoryType type, String title, String content, double importance,
                           Instant validUntil, EvidenceRef evidence, Sensitivity sensitivity,
                           Map<String, String> metadata) { }
    record CorrectCommand(String idempotencyKey, UUID memoryId, String replacementTitle,
                          String replacementContent, EvidenceRef evidence) { }
    record ConfirmCommand(String idempotencyKey, UUID memoryId, EvidenceRef evidence) { }
    record RetractCommand(String idempotencyKey, UUID memoryId, String reason,
                          String operator, boolean confirmed) { }
    record RecallFeedback(String injectionEventId, String sessionId, java.util.Set<UUID> memoryIds,
                          FeedbackKind kind) { }
    enum FeedbackKind { USED, CONFIRMED, CORRECTED, IGNORED, CO_OCCURRED }
    record WriteResult(UUID memoryId, long revision, MemoryStatus status, boolean duplicate,
                       String reason) { }
}
