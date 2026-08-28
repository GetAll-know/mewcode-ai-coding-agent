package com.codepilot.memory.v2;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.codepilot.memory.MemoryScanner;
import com.codepilot.memory.v2.api.*;
import com.codepilot.memory.v2.migration.MigrationReceiptStore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Read-only legacy discovery followed by explicit, idempotent V2 import. */
public final class LegacyMemoryMigrator {
    public static final String RULE_VERSION = "legacy-memory-import-v1";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_LEGACY_CONTENT = 20_000;
    private final MemoryService memory;
    private final Map<MemoryScope, String> scopeKeys;
    private final Path userLegacyDirectory;
    private final Path projectLegacyDirectory;
    private final MigrationReceiptStore receipts;

    public LegacyMemoryMigrator(MemoryService memory, Map<MemoryScope, String> scopeKeys,
                                Path userLegacyDirectory, Path projectLegacyDirectory) {
        this(memory, scopeKeys, userLegacyDirectory, projectLegacyDirectory,
                defaultReceiptPath(userLegacyDirectory));
    }

    public LegacyMemoryMigrator(MemoryService memory, Map<MemoryScope, String> scopeKeys,
                                Path userLegacyDirectory, Path projectLegacyDirectory,
                                Path receiptPath) {
        this.memory = java.util.Objects.requireNonNull(memory);
        this.scopeKeys = Map.copyOf(scopeKeys);
        this.userLegacyDirectory = normalize(userLegacyDirectory);
        this.projectLegacyDirectory = normalize(projectLegacyDirectory);
        try { this.receipts = new MigrationReceiptStore(receiptPath); }
        catch (Exception failure) { throw new IllegalStateException("cannot open migration receipt store", failure); }
    }

    public MigrationReport preview() { return migrate(false, false); }

    public MigrationReport importAll(boolean confirmed) {
        if (!confirmed) throw new IllegalArgumentException("legacy memory import requires explicit confirmation");
        return migrate(true, true);
    }

    private MigrationReport migrate(boolean write, boolean confirmed) {
        var imported = new ArrayList<String>();
        var rejected = new ArrayList<RejectedItem>();
        var failures = new ArrayList<String>();
        var observations = new ArrayList<ImportObservation>();
        List<LegacyItem> items = new ArrayList<>();
        discoverJson(userLegacyDirectory, MemoryScope.USER, items, failures);
        discoverJson(projectLegacyDirectory, MemoryScope.PROJECT, items, failures);
        discoverMarkdown(userLegacyDirectory, MemoryScope.USER, items, failures);
        discoverMarkdown(projectLegacyDirectory, MemoryScope.PROJECT, items, failures);
        for (LegacyItem item : items) {
            if (item.content().length() > MAX_LEGACY_CONTENT) {
                rejected.add(new RejectedItem(item.sourceHash(), "content-too-large"));
                continue;
            }
            if (com.codepilot.security.SensitiveText.redact(item.content()).hitCount() > 0) {
                rejected.add(new RejectedItem(item.sourceHash(), "sensitive-content"));
                continue;
            }
            String scopeKey = scopeKeys.get(item.scope());
            if (scopeKey == null) {
                rejected.add(new RejectedItem(item.sourceHash(), "scope-unavailable"));
                continue;
            }
            if (!write) continue;
            try {
                var evidence = new EvidenceRef("legacy:" + item.sourceHash(),
                        "legacy-" + item.sourceHash().substring(0, 16), List.of(0L),
                        "LEGACY_IMPORT", RULE_VERSION, "", item.sourceHash(), EvidenceStatus.ACTIVE);
                var result = memory.remember(new MemoryService.RememberCommand(
                        RULE_VERSION + ":" + item.sourceHash(), item.scope(), scopeKey,
                        item.type(), item.title(), item.content(), .6, null, evidence,
                        Sensitivity.INTERNAL, Map.of("migrationRule", RULE_VERSION)));
                imported.add(result.memoryId().toString());
                observations.add(new ImportObservation(item, result));
            } catch (Exception failure) {
                failures.add(failure.getClass().getSimpleName() + ":" + item.sourceHash());
            }
        }
        ValidationSummary validation = write
                ? validate(observations, failures) : ValidationSummary.notRun();
        String receiptId = "";
        if (write && confirmed) {
            try {
                receiptId = receipts.append(RULE_VERSION, items.size(),
                        items.stream().map(LegacyItem::sourceHash).toList(), imported,
                        rejected.size(), failures.size()).receiptId();
            } catch (Exception failure) {
                throw new IllegalStateException("cannot persist migration receipt", failure);
            }
        }
        return new MigrationReport(items.size(), imported, rejected, failures,
                write && confirmed, receiptId, validation);
    }

    private ValidationSummary validate(List<ImportObservation> observations, List<String> failures) {
        int verified = 0;
        int scopeMismatches = 0;
        int hashMismatches = 0;
        int conflicts = 0;
        int recallFailures = 0;
        for (ImportObservation observation : observations) {
            LegacyItem item = observation.item();
            MemoryService.WriteResult write = observation.write();
            try {
                UUID id = write.memoryId();
                MemoryPage page = memory.inspect(new MemoryFilter("", Set.of(), Set.of(), Set.of(id), 1, ""));
                if (page.items().size() != 1) {
                    failures.add("validation-missing:" + item.sourceHash());
                    continue;
                }
                MemoryRecord record = page.items().getFirst();
                boolean scopeValid = record.scope() == item.scope()
                        && record.scopeKey().equals(scopeKeys.get(item.scope()));
                if (!scopeValid) scopeMismatches++;
                boolean hashValid = record.contentHash().equals(hash(normalizeContent(item.content())))
                        && record.evidenceSet().stream().anyMatch(evidence ->
                        evidence.evidenceId().equals("legacy:" + item.sourceHash())
                                && evidence.contentHash().equals(item.sourceHash()));
                if (!hashValid) hashMismatches++;
                boolean conflict = record.status() == MemoryStatus.CANDIDATE
                        && "conflict-needs-confirmation".equals(write.reason());
                if (conflict) conflicts++;
                boolean recallValid = conflict || recallable(record, item);
                if (!recallValid) recallFailures++;
                if (scopeValid && hashValid && recallValid) verified++;
            } catch (Exception failure) {
                failures.add("validation-" + failure.getClass().getSimpleName() + ":" + item.sourceHash());
            }
        }
        return new ValidationSummary(true, observations.size(), verified, scopeMismatches,
                hashMismatches, conflicts, recallFailures);
    }

    private boolean recallable(MemoryRecord record, LegacyItem item) throws Exception {
        ScopeParts parts = scopeParts(record.scopeKey(), record.scope());
        MemoryContext context = memory.prepareTurn(new MemoryQuery(parts.profileId(), parts.projectId(),
                "migration-validator", "migration-validation-" + item.sourceHash().substring(0, 16),
                "turn-1", item.title() + " " + item.content(), WorkingMemorySnapshot.empty(),
                List.of(), Set.of(), Set.of(), Set.of(), 8_000, 32_000));
        return context.memoryIds().contains(record.id());
    }

    private static ScopeParts scopeParts(String scopeKey, MemoryScope scope) {
        String marker = scope == MemoryScope.USER ? ":user" : ":project:";
        int markerIndex = scopeKey.indexOf(marker);
        if (!scopeKey.startsWith("profile:") || markerIndex <= "profile:".length()) {
            throw new IllegalArgumentException("unsupported migration scope key");
        }
        String profile = scopeKey.substring("profile:".length(), markerIndex);
        String project = scope == MemoryScope.USER ? "migration-validation"
                : scopeKey.substring(markerIndex + marker.length());
        if (project.isBlank()) throw new IllegalArgumentException("project id is required");
        return new ScopeParts(profile, project);
    }

    public RollbackReport rollback(String receiptId, String actor, String reason, boolean confirmed) {
        if (!confirmed) throw new IllegalArgumentException("migration rollback requires explicit confirmation");
        try {
            var receipt = receipts.find(receiptId).orElseThrow(() ->
                    new IllegalArgumentException("unknown migration receipt: " + receiptId));
            if (receipt.rolledBack()) {
                return new RollbackReport(receiptId, receipt.memoryIds(), List.of(), true);
            }
            var retracted = new ArrayList<String>();
            var failures = new ArrayList<String>();
            for (String value : receipt.memoryIds()) {
                try {
                    var result = memory.retract(new MemoryService.RetractCommand(
                            "migration-rollback:" + receiptId + ":" + value,
                            java.util.UUID.fromString(value), reason, actor, true));
                    retracted.add(result.memoryId().toString());
                } catch (Exception failure) {
                    boolean alreadyRetracted;
                    try {
                        var page = memory.inspect(new MemoryFilter("", java.util.Set.of(),
                                java.util.Set.of(MemoryStatus.RETRACTED),
                                java.util.Set.of(java.util.UUID.fromString(value)), 1, ""));
                        alreadyRetracted = !page.items().isEmpty();
                    } catch (Exception ignored) { alreadyRetracted = false; }
                    if (alreadyRetracted) retracted.add(value);
                    else failures.add(failure.getClass().getSimpleName() + ":" + value);
                }
            }
            if (failures.isEmpty()) receipts.markRolledBack(receiptId, actor);
            return new RollbackReport(receiptId, retracted, failures, failures.isEmpty());
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalStateException("cannot roll back migration", failure);
        }
    }

    private static void discoverJson(Path directory, MemoryScope fallbackScope,
                                     List<LegacyItem> target, List<String> failures) {
        if (directory == null) return;
        Path file = directory.resolve("auto_memory.json").normalize();
        if (!safeRegularFile(directory, file)) return;
        try {
            List<Map<String, Object>> values = MAPPER.readValue(Files.readAllBytes(file), new TypeReference<>() { });
            int index = 0;
            for (Map<String, Object> value : values) {
                String content = String.valueOf(value.getOrDefault("content", "")).strip();
                if (content.isBlank()) { index++; continue; }
                String legacyType = String.valueOf(value.getOrDefault("type", ""));
                MemoryScope scope = switch (legacyType) {
                    case "user", "feedback" -> MemoryScope.USER;
                    case "project", "reference" -> MemoryScope.PROJECT;
                    default -> fallbackScope;
                };
                MemoryType type = switch (legacyType) {
                    case "user" -> MemoryType.PREFERENCE;
                    case "feedback" -> MemoryType.FEEDBACK;
                    case "project" -> MemoryType.FACT;
                    case "reference" -> MemoryType.FACT;
                    default -> MemoryType.FACT;
                };
                String sourceHash = hash(RULE_VERSION + "|json|" + index + "|" + content);
                target.add(new LegacyItem(scope, type, title(content, legacyType), content, sourceHash));
                index++;
            }
        } catch (Exception failure) {
            failures.add("json-read:" + failure.getClass().getSimpleName());
        }
    }

    private static void discoverMarkdown(Path directory, MemoryScope scope,
                                         List<LegacyItem> target, List<String> failures) {
        if (directory == null || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
        try {
            for (var header : MemoryScanner.scanMemoryFiles(directory, scope.name().toLowerCase(Locale.ROOT))) {
                Path file = Path.of(header.filePath()).toAbsolutePath().normalize();
                if (!safeRegularFile(directory, file)) continue;
                String content = Files.readString(file, StandardCharsets.UTF_8).strip();
                if (content.isBlank()) continue;
                MemoryType type = switch (header.type()) {
                    case "user" -> MemoryType.PREFERENCE;
                    case "feedback" -> MemoryType.FEEDBACK;
                    default -> MemoryType.FACT;
                };
                String sourceHash = hash(RULE_VERSION + "|markdown|" + content);
                String title = header.description().isBlank() ? header.filename() : header.description();
                target.add(new LegacyItem(scope, type, title, content, sourceHash));
            }
        } catch (Exception failure) {
            failures.add("markdown-read:" + failure.getClass().getSimpleName());
        }
    }

    private static boolean safeRegularFile(Path root, Path file) {
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(file)) return false;
            Path canonicalRoot = root.toRealPath(LinkOption.NOFOLLOW_LINKS);
            Path canonicalFile = file.toRealPath(LinkOption.NOFOLLOW_LINKS);
            return canonicalFile.startsWith(canonicalRoot);
        } catch (Exception failure) { return false; }
    }

    private static String title(String content, String type) {
        String line = content.lines().filter(value -> !value.isBlank()).findFirst().orElse("Legacy memory");
        if (line.length() > 100) line = line.substring(0, 100);
        return (type == null || type.isBlank() ? "Legacy" : "Legacy " + type) + ": " + line;
    }
    private static Path normalize(Path value) { return value == null ? null : value.toAbsolutePath().normalize(); }
    private static Path defaultReceiptPath(Path userLegacyDirectory) {
        Path root = userLegacyDirectory == null
                ? Path.of(System.getProperty("user.home"), ".codepilot", "memory")
                : userLegacyDirectory.toAbsolutePath().normalize();
        return root.resolve("v2-migration-receipts.jsonl");
    }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception failure) { throw new IllegalStateException(failure); }
    }
    private static String normalizeContent(String value) {
        return value.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private record LegacyItem(MemoryScope scope, MemoryType type, String title,
                              String content, String sourceHash) { }
    private record ImportObservation(LegacyItem item, MemoryService.WriteResult write) { }
    private record ScopeParts(String profileId, String projectId) { }
    public record RejectedItem(String sourceHash, String reasonCode) { }
    public record MigrationReport(int discovered, List<String> importedMemoryIds,
                                  List<RejectedItem> rejected, List<String> failures,
                                  boolean applied, String receiptId, ValidationSummary validation) {
        public MigrationReport {
            importedMemoryIds = List.copyOf(importedMemoryIds);
            rejected = List.copyOf(rejected);
            failures = List.copyOf(failures);
            receiptId = receiptId == null ? "" : receiptId;
            validation = validation == null ? ValidationSummary.notRun() : validation;
        }
    }
    public record ValidationSummary(boolean performed, int expectedImports, int verifiedImports,
                                    int scopeMismatches, int hashMismatches, int conflicts,
                                    int recallFailures) {
        public ValidationSummary {
            if (expectedImports < 0 || verifiedImports < 0 || scopeMismatches < 0
                    || hashMismatches < 0 || conflicts < 0 || recallFailures < 0) {
                throw new IllegalArgumentException("migration validation counts must be non-negative");
            }
        }
        public static ValidationSummary notRun() {
            return new ValidationSummary(false, 0, 0, 0, 0, 0, 0);
        }
        public boolean complete() {
            return performed && verifiedImports == expectedImports
                    && scopeMismatches == 0 && hashMismatches == 0 && recallFailures == 0;
        }
    }
    public record RollbackReport(String receiptId, List<String> retractedMemoryIds,
                                 List<String> failures, boolean complete) {
        public RollbackReport {
            receiptId = receiptId == null ? "" : receiptId;
            retractedMemoryIds = List.copyOf(retractedMemoryIds);
            failures = List.copyOf(failures);
        }
    }
}
