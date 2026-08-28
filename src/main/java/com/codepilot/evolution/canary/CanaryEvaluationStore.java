package com.codepilot.evolution.canary;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class CanaryEvaluationStore {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Path path;
    private final Map<String, VersionEvaluation> values = new LinkedHashMap<>();

    public CanaryEvaluationStore(Path path) throws Exception {
        this.path = path;
        if (Files.isRegularFile(path)) for (String line : Files.readAllLines(path)) if (!line.isBlank()) {
            VersionEvaluation value = MAPPER.readValue(line, VersionEvaluation.class);
            values.put(key(value), value);
        }
    }

    public synchronized boolean append(VersionEvaluation evaluation) throws Exception {
        String key = key(evaluation);
        VersionEvaluation old = values.get(key);
        if (old != null) {
            if (!old.equals(evaluation)) throw new IllegalStateException("evaluation key collision: " + key);
            return false;
        }
        if (path.getParent() != null) Files.createDirectories(path.getParent());
        Files.writeString(path, MAPPER.writeValueAsString(evaluation) + System.lineSeparator(),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        values.put(key, evaluation);
        return true;
    }
    public synchronized List<VersionEvaluation> list() { return List.copyOf(values.values()); }
    private static String key(VersionEvaluation value) {
        return value.sessionId() + "\0" + value.skillName() + "\0" + value.versionId();
    }
}
