package com.codepilot.evolution.job;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Append-only retry queue projection; a crashed RUNNING job resumes as RETRY_WAIT. */
public final class EvolutionJobStore {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Path path;
    private final Map<String, EvolutionJobSnapshot> latest = new LinkedHashMap<>();
    public EvolutionJobStore(Path path) throws Exception {
        this.path = path;
        if (Files.isRegularFile(path)) for (String line : Files.readAllLines(path)) if (!line.isBlank()) {
            var snapshot = MAPPER.readValue(line, EvolutionJobSnapshot.class);
            latest.put(snapshot.id(), snapshot);
        }
    }
    public synchronized void save(EvolutionJob job) throws Exception {
        EvolutionJobSnapshot snapshot = job.snapshot();
        if (path.getParent() != null) Files.createDirectories(path.getParent());
        Files.writeString(path, MAPPER.writeValueAsString(snapshot) + System.lineSeparator(),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        latest.put(snapshot.id(), snapshot);
    }
    public synchronized List<EvolutionJob> resumable() {
        return latest.values().stream().filter(s -> s.status() == EvolutionJobStatus.PENDING
                        || s.status() == EvolutionJobStatus.RETRY_WAIT || s.status() == EvolutionJobStatus.RUNNING)
                .map(EvolutionJob::new).toList();
    }
    public synchronized List<EvolutionJobSnapshot> statuses() { return List.copyOf(latest.values()); }
}
