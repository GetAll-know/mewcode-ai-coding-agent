package com.codepilot.memory.v2.retrieval;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeterministicTokenizerTest {
    private final DeterministicTokenizer tokenizer = new DeterministicTokenizer();

    @Test void indexesChineseCharactersBigramsCodeIdentifiersAndPaths() {
        var tokens = tokenizer.tokenize("记忆插件 MemoryContext src/main/MemoryStore.java ERR_404 v2.1");

        assertTrue(tokens.contains("记"));
        assertTrue(tokens.contains("记忆"));
        assertTrue(tokens.contains("memorycontext"));
        assertTrue(tokens.contains("memory"));
        assertTrue(tokens.contains("context"));
        assertTrue(tokens.contains("src/main/memorystore.java"));
        assertTrue(tokens.contains("store"));
        assertTrue(tokens.contains("err_404"));
        assertTrue(tokens.contains("v2.1"));
    }

    @Test void normalizationIsLocaleIndependentAndRepeatable() {
        assertEquals("memory v2.1", tokenizer.normalize("Ｍｅｍｏｒｙ   V2.1"));
        assertEquals(tokenizer.tokenize("配置检查"), tokenizer.tokenize("配置检查"));
    }

    @Test void fallbackEstimatorChargesTwentyPercentSafetyCapacity() {
        var estimator = new ConservativeTokenEstimator();
        // Three ASCII characters are treated as one base token, then charged at 125%.
        assertEquals(125, estimator.estimate("a".repeat(300)));
        assertEquals(ConservativeTokenEstimator.VERSION, estimator.version());
    }
}
