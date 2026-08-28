package com.codepilot.memory.v2;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;

class MemoryArchitectureBoundaryTest {
    @Test void tuiDoesNotOrchestrateRecallExtractionOrFullMemoryInjection() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/codepilot/tui/CodePilotModel.java"));
        assertFalse(source.contains("prefetchRelevantMemories"));
        assertFalse(source.contains("triggerMemoryExtraction"));
        assertFalse(source.contains("setMemoryContent"));
        assertFalse(source.contains("memoryManager.recall"));
        assertFalse(source.contains("memoryManager.extract"));
    }
}
