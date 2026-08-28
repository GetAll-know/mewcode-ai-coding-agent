package com.codepilot.session.working;

import com.codepilot.memory.v2.api.WorkingMemorySnapshot;
import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.SessionEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;

/** Deterministic, read-only working-memory projection owned by the Session subsystem. */
public final class SessionWorkingMemoryProjection {
    private SessionWorkingMemoryProjection() { }

    public static WorkingMemorySnapshot project(List<? extends SessionEvent> events) {
        String summary = "";
        boolean compacted = false;
        var constraints = new LinkedHashSet<String>();
        var pending = new LinkedHashSet<String>();
        var changedFiles = new LinkedHashSet<String>();
        var verification = new LinkedHashMap<String, String>();
        if (events != null) {
            for (SessionEvent event : events) {
                var data = event.data();
                switch (event.type()) {
                    case EventTypes.COMPACTION_SUMMARY -> {
                        summary = data.path("summary").asText("");
                        compacted = true;
                    }
                    case EventTypes.PLAN_CHANGED -> collectText(data, constraints, "constraint", "constraints");
                    case EventTypes.TODO_CHANGED -> collectText(data, pending, "item", "items");
                    case EventTypes.TOOL_CALL -> {
                        String name = data.path("name").asText("");
                        if (name.contains("Write") || name.contains("Edit") || name.contains("Patch")) {
                            var arguments = data.path("arguments");
                            String path = arguments.path("path").asText(arguments.path("file_path").asText(""));
                            if (!path.isBlank()) changedFiles.add(path);
                        }
                    }
                    case EventTypes.TOOL_RESULT -> {
                        String name = data.path("name").asText("");
                        if (name.contains("Test") || name.contains("Build") || name.contains("Compile")) {
                            verification.put(name, data.path("is_error").asBoolean() ? "failed" : "passed");
                        }
                    }
                    default -> { }
                }
            }
        }
        return new WorkingMemorySnapshot(summary, List.copyOf(constraints), List.copyOf(pending),
                List.copyOf(changedFiles), verification, compacted);
    }

    private static void collectText(com.fasterxml.jackson.databind.JsonNode data,
                                    java.util.Set<String> target, String scalar, String many) {
        String value = data.path(scalar).asText("");
        if (!value.isBlank()) target.add(value);
        var values = data.path(many);
        if (values.isArray()) values.forEach(item -> {
            if (item.isTextual() && !item.asText().isBlank()) target.add(item.asText());
        });
    }
}
