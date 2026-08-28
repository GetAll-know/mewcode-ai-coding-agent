package com.codepilot.memory.v2;

import com.codepilot.memory.v2.api.*;
import com.codepilot.memory.v2.api.MemoryStore.MemoryEvent;
import com.codepilot.memory.v2.store.JsonlMemoryStore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Routes writes to one scope while exposing a unified read projection. */
public final class ScopedMemoryStore implements MemoryStore {
    private final Map<String, JsonlMemoryStore> stores;

    public ScopedMemoryStore(Map<String, JsonlMemoryStore> stores) {
        if (stores == null || stores.isEmpty()) throw new IllegalArgumentException("at least one memory store is required");
        this.stores = Map.copyOf(stores);
    }

    public JsonlMemoryStore storeFor(String scopeKey) {
        JsonlMemoryStore store = stores.get(scopeKey);
        if (store == null) throw new IllegalArgumentException("memory scope is unavailable: " + scopeKey);
        return store;
    }

    public boolean supports(String scopeKey) { return stores.containsKey(scopeKey); }

    @Override public AppendResult append(MemoryEvent event) throws Exception {
        return storeFor(event.scopeKey()).append(event);
    }

    @Override public MemoryPage current(MemoryFilter filter) throws Exception {
        if (!filter.scopeKey().isBlank()) return storeFor(filter.scopeKey()).current(filter);
        var values = filter(allCurrent(), filter);
        int offset = parseCursor(filter.cursor(), values.size());
        int end = Math.min(values.size(), offset + filter.limit());
        return new MemoryPage(values.subList(offset, end), end < values.size() ? Integer.toString(end) : "");
    }

    @Override public List<MemoryEvent> history(UUID memoryId) throws Exception {
        var values = new ArrayList<MemoryEvent>();
        for (JsonlMemoryStore store : stores.values()) values.addAll(store.history(memoryId));
        values.sort(Comparator.comparing(MemoryEvent::time).thenComparing(MemoryEvent::scopeKey)
                .thenComparingLong(MemoryEvent::sequence));
        return List.copyOf(values);
    }

    @Override public List<MemoryRecord> allCurrent() throws Exception {
        var values = new LinkedHashMap<UUID, MemoryRecord>();
        for (JsonlMemoryStore store : stores.values()) {
            for (MemoryRecord record : store.allCurrent()) {
                MemoryRecord previous = values.putIfAbsent(record.id(), record);
                if (previous != null) throw new IllegalStateException("memory id exists in multiple scopes: " + record.id());
            }
        }
        return values.values().stream().sorted(Comparator.comparing(MemoryRecord::id)).toList();
    }

    public MemoryRecord require(UUID id) throws Exception {
        return allCurrent().stream().filter(record -> record.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown memory: " + id));
    }

    public void rebuildAll() throws Exception {
        for (JsonlMemoryStore store : stores.values()) store.rebuildProjection();
    }

    public List<JsonlMemoryStore> scopeStores() { return List.copyOf(stores.values()); }

    @Override public void close() throws Exception {
        Exception failure = null;
        for (JsonlMemoryStore store : stores.values()) {
            try { store.close(); }
            catch (Exception closeFailure) {
                if (failure == null) failure = closeFailure; else failure.addSuppressed(closeFailure);
            }
        }
        if (failure != null) throw failure;
    }

    private static List<MemoryRecord> filter(List<MemoryRecord> input, MemoryFilter filter) {
        return input.stream()
                .filter(record -> filter.types().isEmpty() || filter.types().contains(record.type()))
                .filter(record -> filter.statuses().isEmpty() || filter.statuses().contains(record.status()))
                .filter(record -> filter.ids().isEmpty() || filter.ids().contains(record.id()))
                .toList();
    }

    private static int parseCursor(String cursor, int size) {
        if (cursor == null || cursor.isBlank()) return 0;
        try {
            int value = Integer.parseInt(cursor);
            if (value < 0 || value > size) throw new IllegalArgumentException("invalid memory cursor");
            return value;
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("invalid memory cursor", failure);
        }
    }
}
