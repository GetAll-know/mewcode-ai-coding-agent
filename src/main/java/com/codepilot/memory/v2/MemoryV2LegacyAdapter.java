package com.codepilot.memory.v2;

import com.codepilot.conversation.ConversationManager;
import com.codepilot.llm.LlmClient;
import com.codepilot.memory.provider.MemoryProvider;
import com.codepilot.memory.v2.api.MemoryFilter;
import com.codepilot.memory.v2.api.MemoryService;
import com.codepilot.memory.v2.api.MemoryStatus;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/** Read-only transition adapter. Recall and extraction are owned by Memory V2. */
public final class MemoryV2LegacyAdapter implements MemoryProvider {
    private final MemoryService service;
    private final Path userDirectory;
    private final Path projectDirectory;
    public MemoryV2LegacyAdapter(MemoryService service, Path userDirectory, Path projectDirectory) {
        this.service = java.util.Objects.requireNonNull(service);
        this.userDirectory = userDirectory;
        this.projectDirectory = projectDirectory;
    }
    @Override public List<String> longTermMemories() {
        try { return service.inspect(new MemoryFilter("", Set.of(), Set.of(MemoryStatus.ACTIVE),
                Set.of(), 10_000, "")).items().stream().map(record -> record.content()).toList(); }
        catch (Exception failure) { return List.of(); }
    }
    @Override public boolean shouldExtract() { return false; }
    @Override public void extract(LlmClient client, ConversationManager conversation) { }
    @Override public void clear() { throw new UnsupportedOperationException("bulk memory clear is not supported"); }
    @Override public Path userMemoryDirectory() { return userDirectory; }
    @Override public Path projectMemoryDirectory() { return projectDirectory; }
    @Override public RecallResult recall(String query, List<String> recentTools,
                                         Set<String> alreadySurfaced, Selector selector) {
        return new RecallResult("", "memory-v2-uses-turn-context");
    }
}
