package com.codepilot.memory.provider;

import com.codepilot.conversation.ConversationManager;
import com.codepilot.llm.LlmClient;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

public interface MemoryProvider {
    List<String> longTermMemories();
    boolean shouldExtract();
    void extract(LlmClient client, ConversationManager conversation);
    void clear();
    Path userMemoryDirectory();
    Path projectMemoryDirectory();
    RecallResult recall(String query, List<String> recentTools,
                        Set<String> alreadySurfaced, Selector selector);

    @FunctionalInterface
    interface Selector { String select(String systemPrompt, String userMessage) throws Exception; }

    /** Failure reason is observable; recalled content is deliberately excluded from telemetry fields. */
    record RecallResult(String context, String degradedReason) {
        public RecallResult {
            context = context == null ? "" : context;
            degradedReason = degradedReason == null ? "" : degradedReason;
        }
        public boolean degraded() { return !degradedReason.isEmpty(); }
    }
}
