package com.codepilot.memory.v2.api;

import java.util.List;

public record MemoryPage(List<MemoryRecord> items, String nextCursor) {
    public MemoryPage {
        items = items == null ? List.of() : List.copyOf(items);
        nextCursor = nextCursor == null ? "" : nextCursor;
    }
}
