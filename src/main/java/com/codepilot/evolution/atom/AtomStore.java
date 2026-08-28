package com.codepilot.evolution.atom;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class AtomStore {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Path path;
    private final Map<String, TrajectoryAtom> atoms = new LinkedHashMap<>();

    public AtomStore(Path path) throws Exception {
        this.path = path;
        if (Files.isRegularFile(path)) {
            for (String line : Files.readAllLines(path)) if (!line.isBlank()) {
                TrajectoryAtom atom = MAPPER.readValue(line, TrajectoryAtom.class);
                atoms.put(atom.id(), atom);
            }
        }
    }

    public synchronized boolean append(TrajectoryAtom atom) throws Exception {
        TrajectoryAtom existing = atoms.get(atom.id());
        if (existing != null) {
            if (!existing.equals(atom)) throw new IllegalStateException("atom id collision: " + atom.id());
            return false;
        }
        if (path.getParent() != null) Files.createDirectories(path.getParent());
        Files.writeString(path, MAPPER.writeValueAsString(atom) + System.lineSeparator(),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        atoms.put(atom.id(), atom);
        return true;
    }

    public synchronized List<TrajectoryAtom> list() { return List.copyOf(atoms.values()); }
}
