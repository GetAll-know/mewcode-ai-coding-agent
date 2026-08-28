package com.codepilot.memory.v2.retrieval;

import com.codepilot.memory.v2.api.MemoryQuery;
import com.codepilot.memory.v2.api.MemoryRecord;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Optional bounded model reranker. Scores must be finite values between zero and one. */
public interface ModelRerankProvider {
    Map<UUID, Double> score(MemoryQuery query, List<Candidate> candidates,
                            Duration deadline) throws Exception;

    default String version() {
        return "model-rerank-provider";
    }

    record Candidate(MemoryRecord record, double baselineScore) {
        public Candidate {
            if (record == null) throw new IllegalArgumentException("record is required");
            if (!Double.isFinite(baselineScore) || baselineScore < 0 || baselineScore > 1) {
                throw new IllegalArgumentException("baselineScore must be between zero and one");
            }
        }
    }
}
