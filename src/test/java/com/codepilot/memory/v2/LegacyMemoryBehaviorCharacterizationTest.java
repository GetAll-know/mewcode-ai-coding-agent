package com.codepilot.memory.v2;

import com.codepilot.conversation.ConversationManager;
import com.codepilot.memory.MemoryManager;
import com.codepilot.memory.MemoryRecall;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class LegacyMemoryBehaviorCharacterizationTest {
    @TempDir Path temporary;

    @Test void jsonFullInjectionFiveTurnExtractionAndMarkdownSideRecallRemainReproducible() throws Exception {
        Path userHome = Files.createDirectories(temporary.resolve("home"));
        Path project = Files.createDirectories(temporary.resolve("project"));
        Path userMemory = Files.createDirectories(userHome.resolve(".codepilot/memory"));
        Path projectMemory = Files.createDirectories(project.resolve(".codepilot/memory"));
        Files.writeString(userMemory.resolve("auto_memory.json"),
                "[{\"content\":\"user legacy memory\",\"timestamp\":\"t\",\"type\":\"user\"}]");
        Files.writeString(projectMemory.resolve("auto_memory.json"),
                "[{\"content\":\"project legacy memory\",\"timestamp\":\"t\",\"type\":\"project\"}]");
        Files.writeString(projectMemory.resolve("legacy-tip.md"), """
                ---
                description: legacy side recall
                ---
                Markdown legacy memory body
                """);
        String oldHome = System.getProperty("user.home");
        System.setProperty("user.home", userHome.toString());
        try {
            MemoryManager manager = new MemoryManager(project.toString());
            assertEquals(Set.of("user legacy memory", "project legacy memory"),
                    Set.copyOf(manager.getMemories()));
            ConversationManager conversation = new ConversationManager();
            manager.injectMemories(conversation);
            assertEquals(2, conversation.getMessages().size());
            assertTrue(conversation.getMessages().getFirst().getContent().contains("user legacy memory"));
            assertTrue(conversation.getMessages().getFirst().getContent().contains("project legacy memory"));
            for (int turn = 1; turn < 5; turn++) assertFalse(manager.shouldExtract());
            assertTrue(manager.shouldExtract());

            var recalled = MemoryRecall.findRelevantMemories("legacy", userMemory, projectMemory,
                    List.of(), Set.of(), (system, user) ->
                            "{\"selected_memories\":[\"legacy-tip.md\"]}");
            assertEquals(1, recalled.size());
            assertTrue(MemoryRecall.renderReminder(recalled).contains("Markdown legacy memory body"));
        } finally {
            if (oldHome == null) System.clearProperty("user.home");
            else System.setProperty("user.home", oldHome);
        }
    }
}
