package com.codepilot.compact.provider;

import com.codepilot.compact.RecoveryState;
import com.codepilot.conversation.ConversationManager;
import com.codepilot.llm.LlmClient;

import java.util.List;
import java.util.Map;

public interface CompactionProvider {
    static CompactionProvider legacy() { return new ContextCompactorProvider(); }

    Result manage(Request request);
    Result force(Request request);

    record UsageAnchor(int baselineTokens, int anchorCount) {
        public UsageAnchor {
            if (baselineTokens < 0 || anchorCount < 0) {
                throw new IllegalArgumentException("usage anchor values must be non-negative");
            }
        }
    }

    record Request(ConversationManager conversation, LlmClient client,
                   int contextWindow, int maxOutput, String workDir,
                   String sessionId, RecoveryState recovery,
                   List<Map<String, Object>> toolSchemas, UsageAnchor usageAnchor) {
        public Request {
            if (conversation == null || client == null) {
                throw new IllegalArgumentException("conversation and client are required");
            }
            toolSchemas = toolSchemas == null ? List.of() : List.copyOf(toolSchemas);
        }
    }

    record Result(String message, String summary, boolean compacted, int sizeBefore, int sizeAfter) {
        public Result {
            message = message == null ? "" : message;
            summary = summary == null ? "" : summary;
        }
    }
}
