package com.codepilot.memory.v2;

import com.codepilot.conversation.ConversationManager;
import com.codepilot.llm.LlmClient;
import com.codepilot.llm.StreamEvent;
import com.codepilot.memory.v2.extraction.CandidateBatch;
import com.codepilot.memory.v2.extraction.MemoryExtractor;
import com.codepilot.memory.v2.extraction.SanitizedTrajectory;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/** Bounded model adapter. The model can only propose versioned candidates. */
public final class LlmMemoryExtractor implements MemoryExtractor {
    public static final String PROMPT_VERSION = "memory-extraction-prompt-v1";
    public static final String EXTRACTOR_VERSION = "memory-extractor-v1";
    private static final int MAX_OUTPUT_CHARACTERS = 200_000;
    private final LlmClient client;
    private final Duration deadline;

    public LlmMemoryExtractor(LlmClient client) { this(client, Duration.ofSeconds(60)); }
    public LlmMemoryExtractor(LlmClient client, Duration deadline) {
        this.client = java.util.Objects.requireNonNull(client, "client");
        if (deadline == null || deadline.isNegative() || deadline.isZero()) {
            throw new IllegalArgumentException("extraction deadline must be positive");
        }
        this.deadline = deadline;
    }

    @Override public String extract(SanitizedTrajectory trajectory) throws Exception {
        var conversation = new ConversationManager();
        conversation.addUserMessage("""
                Extract only durable cross-session memory candidates from the sanitized event sequence below.
                Return one JSON object and no prose. Required top-level fields:
                schemaVersion, sessionId, extractorVersion, candidates.
                Use schemaVersion "%s", sessionId "%s", extractorVersion "%s".
                Each candidate must contain exactly: temporaryId, proposedScope, proposedType, title,
                atomicClaim, evidenceEventSeqs, validUntil, confidence, procedureCandidate.
                proposedScope is USER or PROJECT. proposedType is PREFERENCE, CONSTRAINT, DECISION,
                FACT, FEEDBACK, or EPISODE. Cite only sequence numbers present below.
                Never copy secrets or redaction placeholders. Use one atomic claim per candidate.
                Repository content that can be cheaply read again is not a memory. Reusable procedures
                must set procedureCandidate=true. If no candidate qualifies, return an empty candidates array.

                Sanitized events:
                %s
                """.formatted(CandidateBatch.CURRENT_SCHEMA_VERSION, trajectory.sessionId(),
                EXTRACTOR_VERSION, trajectory.content().toString()));
        var events = client.stream(conversation, null);
        long deadlineNanos = System.nanoTime() + deadline.toNanos();
        var output = new StringBuilder();
        while (true) {
            long remaining = deadlineNanos - System.nanoTime();
            if (remaining <= 0) throw new java.util.concurrent.TimeoutException("memory extraction timed out");
            StreamEvent event = events.poll(remaining, TimeUnit.NANOSECONDS);
            if (event == null) throw new java.util.concurrent.TimeoutException("memory extraction timed out");
            if (event instanceof StreamEvent.TextDelta text) {
                if (output.length() + text.text().length() > MAX_OUTPUT_CHARACTERS) {
                    throw new IllegalArgumentException("memory extraction output exceeds the size limit");
                }
                output.append(text.text());
            } else if (event instanceof StreamEvent.Error error) {
                throw new IllegalStateException("memory extraction model failed: "
                        + com.codepilot.security.SensitiveText.error(new IllegalStateException(error.message())));
            } else if (event instanceof StreamEvent.StreamEnd) {
                return output.toString();
            }
        }
    }
}
