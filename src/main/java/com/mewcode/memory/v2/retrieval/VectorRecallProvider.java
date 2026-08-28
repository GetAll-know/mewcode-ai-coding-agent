package com.mewcode.memory.v2.retrieval;

import com.mewcode.memory.v2.api.MemoryQuery;
import com.mewcode.memory.v2.api.MemoryRecord;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Optional semantic route. Implementations must not return memory content in errors or logs. */
@FunctionalInterface
public interface VectorRecallProvider {
    Map<UUID, Double> score(MemoryQuery query, List<MemoryRecord> candidates,
                            Duration remaining) throws Exception;
}
