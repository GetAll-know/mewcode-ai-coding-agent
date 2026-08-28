package com.codepilot.evolution.version;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.codepilot.evolution.synthesis.SkillArtifact;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Content-addressed immutable version store with append-only audit logs. */
public final class SkillVersionStore {
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private static final java.util.concurrent.ConcurrentMap<Path, java.util.concurrent.locks.ReentrantLock> LOCKS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final Path root;

    public SkillVersionStore(Path root) { this.root = root.toAbsolutePath().normalize(); }

    public synchronized SkillVersion saveBaby(SkillArtifact artifact) throws Exception {
        var lock = lock(artifact.name()); lock.lock();
        try {
        validateName(artifact.name());
        String canonical = canonical(artifact);
        String id = digest(canonical);
        Path skillDir = safeSkillDir(artifact.name());
        recoverTemporaryVersions(skillDir);
        Path versionDir = skillDir.resolve("versions").resolve(id);
        if (Files.exists(versionDir)) {
            SkillArtifact existing = loadArtifact(artifact.name(), id);
            if (!canonical(existing).equals(canonical)) throw new IllegalStateException("immutable version collision");
            verifyVersionFiles(versionDir, existing);
        } else {
            Path temp = skillDir.resolve("versions").resolve("." + id + ".tmp-" + java.util.UUID.randomUUID());
            writeVersion(temp, artifact);
            Files.createDirectories(versionDir.getParent());
            try {
                Files.move(temp, versionDir, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temp, versionDir);
            }
        }
        SkillLifecycleManifest manifest = manifest(artifact.name());
        List<String> baby = new ArrayList<>(manifest.baby());
        if (!baby.contains(id)) baby.add(id);
        List<String> sources = new ArrayList<>(manifest.sourceAtomIds());
        for (String value : artifact.sourceAtomIds()) {
            if (!sources.contains(value)) sources.add(value);
        }
        writeManifest(new SkillLifecycleManifest(artifact.name(), manifest.main(), manifest.staging(),
                baby, manifest.pinned(), manifest.disabled(), sources));
        return new SkillVersion(id, artifact.name(), versionDir, artifact);
        } finally { lock.unlock(); }
    }

    public synchronized SkillArtifact loadArtifact(String skillName, String versionId) throws Exception {
        validateVersionId(versionId);
        Path directory = safeSkillDir(skillName).resolve("versions").resolve(versionId).normalize();
        ensureWithin(directory, safeSkillDir(skillName));
        return MAPPER.readValue(directory.resolve("artifact.json").toFile(), SkillArtifact.class);
    }

    public synchronized SkillArtifact verifyVersion(String skillName, String versionId) throws Exception {
        SkillArtifact artifact = loadArtifact(skillName, versionId);
        if (!versionId.equals(digest(canonical(artifact))))
            throw new IllegalStateException("immutable version content address mismatch: " + versionId);
        Path directory = versionDirectory(skillName, versionId);
        verifyVersionFiles(directory, artifact);
        var expected = new java.util.LinkedHashSet<String>();
        expected.add("SKILL.md"); expected.add("artifact.json");
        artifact.references().keySet().forEach(name -> expected.add("references/" + slash(name)));
        artifact.scripts().keySet().forEach(name -> expected.add("scripts/" + slash(name)));
        java.util.Set<String> actual;
        try (var paths = Files.walk(directory)) {
            actual = paths.filter(Files::isRegularFile)
                    .map(directory::relativize).map(Path::toString).map(SkillVersionStore::slash)
                    .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
        }
        if (!expected.equals(actual)) throw new IllegalStateException(
                "immutable version file manifest mismatch: expected=" + expected + " actual=" + actual);
        return artifact;
    }

    public synchronized SkillLifecycleManifest manifest(String skillName) throws Exception {
        Path file = safeSkillDir(skillName).resolve("manifest.json");
        return Files.isRegularFile(file) ? MAPPER.readValue(file.toFile(), SkillLifecycleManifest.class)
                : SkillLifecycleManifest.empty(skillName);
    }

    public synchronized void writeManifest(SkillLifecycleManifest manifest) throws Exception {
        var lock = lock(manifest.skillName()); lock.lock();
        try {
        validateName(manifest.skillName());
        validateReferencedVersions(manifest);
        Path file = safeSkillDir(manifest.skillName()).resolve("manifest.json");
        Files.createDirectories(file.getParent());
        atomicWrite(file, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(manifest));
        } finally { lock.unlock(); }
    }

    public synchronized SkillLifecycleManifest updateManifest(
            String skillName,
            java.util.function.UnaryOperator<SkillLifecycleManifest> update) throws Exception {
        var lock = lock(skillName); lock.lock();
        try {
            SkillLifecycleManifest current = manifest(skillName);
            SkillLifecycleManifest next = java.util.Objects.requireNonNull(update.apply(current),
                    "manifest update returned null");
            if (!skillName.equals(next.skillName()))
                throw new IllegalArgumentException("manifest update changed skill name");
            writeManifest(next);
            return next;
        } finally { lock.unlock(); }
    }

    public synchronized void appendDecision(SkillDecision decision) throws Exception {
        var lock = lock(decision.skillName()); lock.lock();
        try {
        append(safeSkillDir(decision.skillName()).resolve("decisions.jsonl"), decision);
        } finally { lock.unlock(); }
    }

    public synchronized void appendEvaluation(SkillEvaluationRecord evaluation) throws Exception {
        var lock = lock(evaluation.skillName()); lock.lock();
        try {
        append(safeSkillDir(evaluation.skillName()).resolve("evaluations.jsonl"), evaluation);
        } finally { lock.unlock(); }
    }

    public synchronized List<SkillDecision> decisions(String skillName) throws Exception {
        Path path = safeSkillDir(skillName).resolve("decisions.jsonl");
        if (!Files.isRegularFile(path)) return List.of();
        var values = new ArrayList<SkillDecision>();
        for (String line : Files.readAllLines(path)) if (!line.isBlank()) values.add(MAPPER.readValue(line, SkillDecision.class));
        return List.copyOf(values);
    }

    public synchronized List<SkillEvaluationRecord> evaluations(String skillName) throws Exception {
        Path path = safeSkillDir(skillName).resolve("evaluations.jsonl");
        if (!Files.isRegularFile(path)) return List.of();
        var values = new ArrayList<SkillEvaluationRecord>();
        for (String line : Files.readAllLines(path)) if (!line.isBlank())
            values.add(MAPPER.readValue(line, SkillEvaluationRecord.class));
        return List.copyOf(values);
    }

    public Path versionDirectory(String skillName, String versionId) {
        validateVersionId(versionId);
        Path result = safeSkillDir(skillName).resolve("versions").resolve(versionId).normalize();
        ensureWithin(result, safeSkillDir(skillName));
        return result;
    }

    private void validateReferencedVersions(SkillLifecycleManifest manifest) {
        List<String> ids = new ArrayList<>(manifest.baby());
        if (manifest.main() != null) ids.add(manifest.main());
        if (manifest.staging() != null) ids.add(manifest.staging());
        if (manifest.pinned() != null) ids.add(manifest.pinned());
        for (String id : ids) {
            validateVersionId(id);
            if (!Files.isDirectory(versionDirectory(manifest.skillName(), id)))
                throw new IllegalArgumentException("manifest references missing version: " + id);
        }
    }

    private java.util.concurrent.locks.ReentrantLock lock(String skillName) {
        return LOCKS.computeIfAbsent(safeSkillDir(skillName), ignored -> new java.util.concurrent.locks.ReentrantLock());
    }

    private static void recoverTemporaryVersions(Path skillDir) throws Exception {
        Path versions = skillDir.resolve("versions");
        if (!Files.isDirectory(versions)) return;
        try (var paths = Files.list(versions)) {
            for (Path path : paths.filter(p -> p.getFileName().toString().contains(".tmp-")).toList())
                deleteTree(path);
        }
    }

    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) return;
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }

    private static void writeVersion(Path dir, SkillArtifact artifact) throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("SKILL.md"), artifact.skillMarkdown(), StandardCharsets.UTF_8);
        writeTree(dir.resolve("references"), artifact.references());
        writeTree(dir.resolve("scripts"), artifact.scripts());
        Files.write(dir.resolve("artifact.json"), MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(artifact));
    }

    private static void verifyVersionFiles(Path dir, SkillArtifact artifact) throws Exception {
        if (!Files.readString(dir.resolve("SKILL.md")).equals(artifact.skillMarkdown()))
            throw new IllegalStateException("immutable version content was modified: SKILL.md");
        verifyTree(dir.resolve("references"), artifact.references());
        verifyTree(dir.resolve("scripts"), artifact.scripts());
    }

    private static void verifyTree(Path root, Map<String, String> expected) throws Exception {
        for (var entry : expected.entrySet()) {
            Path file = root.resolve(entry.getKey()).normalize();
            ensureWithin(file, root);
            if (!Files.isRegularFile(file) || !Files.readString(file).equals(entry.getValue()))
                throw new IllegalStateException("immutable version content was modified: " + entry.getKey());
        }
    }

    private static void writeTree(Path root, Map<String, String> files) throws Exception {
        for (var entry : files.entrySet()) {
            Path target = root.resolve(entry.getKey()).normalize();
            ensureWithin(target, root);
            Files.createDirectories(target.getParent());
            Files.writeString(target, entry.getValue(), StandardCharsets.UTF_8);
        }
    }

    private static String canonical(SkillArtifact artifact) throws Exception {
        Map<String, Object> ordered = new LinkedHashMap<>();
        ordered.put("name", artifact.name()); ordered.put("description", artifact.description());
        ordered.put("mode", artifact.mode()); ordered.put("allowedTools", artifact.allowedTools().stream().sorted().toList());
        ordered.put("skillMarkdown", normalize(artifact.skillMarkdown()));
        ordered.put("references", sortedNormalized(artifact.references()));
        ordered.put("scripts", sortedNormalized(artifact.scripts()));
        ordered.put("factualSteps", artifact.factualSteps()); ordered.put("sourceAtomIds", artifact.sourceAtomIds());
        ordered.put("sourceEventSeqs", artifact.sourceEventSeqs());
        ordered.put("metadata", artifact.metadata());
        return MAPPER.writeValueAsString(ordered);
    }

    private static Map<String, String> sortedNormalized(Map<String, String> values) {
        Map<String, String> result = new LinkedHashMap<>();
        values.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(e -> result.put(e.getKey(), normalize(e.getValue())));
        return result;
    }

    private static String normalize(String value) { return value.replace("\r\n", "\n").stripTrailing() + "\n"; }
    private static String slash(String value) { return value.replace('\\', '/'); }
    private static String digest(String value) throws Exception { return HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }

    private Path safeSkillDir(String name) {
        validateName(name);
        Path result = root.resolve(name).normalize();
        ensureWithin(result, root);
        return result;
    }
    private static void validateName(String name) {
        if (name == null || !name.matches("[a-z0-9][a-z0-9-]{0,63}")) throw new IllegalArgumentException("invalid skill name");
    }
    private static void validateVersionId(String id) {
        if (id == null || !id.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("invalid version id");
    }
    private static void ensureWithin(Path path, Path root) {
        if (!path.toAbsolutePath().normalize().startsWith(root.toAbsolutePath().normalize()))
            throw new IllegalArgumentException("path escapes skill store");
    }
    private static void atomicWrite(Path file, byte[] bytes) throws Exception {
        Path temp = file.resolveSibling(file.getFileName() + ".tmp-" + java.util.UUID.randomUUID());
        Files.write(temp, bytes, StandardOpenOption.CREATE_NEW);
        try { Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
        catch (java.nio.file.AtomicMoveNotSupportedException e) { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING); }
    }
    private static void append(Path file, Object value) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, MAPPER.writeValueAsString(value) + System.lineSeparator(),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
}
