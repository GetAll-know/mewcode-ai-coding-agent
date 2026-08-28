package com.mewcode.memory.v2.api;

public interface MemoryRetriever {
    RecallSet retrieve(MemoryQuery query, RetrievalBudget budget) throws Exception;
}
