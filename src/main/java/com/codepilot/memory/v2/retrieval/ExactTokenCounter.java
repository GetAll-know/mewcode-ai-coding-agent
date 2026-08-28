package com.codepilot.memory.v2.retrieval;

/** Adapter implemented by the active model provider when exact prompt tokenization is available. */
@FunctionalInterface
public interface ExactTokenCounter {
    int count(String text) throws Exception;

    default String version() {
        return "model-token-counter";
    }
}
