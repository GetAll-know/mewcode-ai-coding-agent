package com.codepilot.memory.v2.api;

import java.util.List;
import java.util.Map;

/** Read-only task state owned and persisted by Session/Compaction. */
public record WorkingMemorySnapshot(String summary, List<String> constraints,
                                    List<String> pendingItems, List<String> changedFiles,
                                    Map<String, String> verificationState, boolean compacted) {
    public WorkingMemorySnapshot {
        summary = summary == null ? "" : summary;
        constraints = constraints == null ? List.of() : List.copyOf(constraints);
        pendingItems = pendingItems == null ? List.of() : List.copyOf(pendingItems);
        changedFiles = changedFiles == null ? List.of() : List.copyOf(changedFiles);
        verificationState = verificationState == null ? Map.of() : Map.copyOf(verificationState);
    }

    public static WorkingMemorySnapshot empty() {
        return new WorkingMemorySnapshot("", List.of(), List.of(), List.of(), Map.of(), false);
    }
}
