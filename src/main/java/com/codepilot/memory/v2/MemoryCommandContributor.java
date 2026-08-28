package com.codepilot.memory.v2;

import com.codepilot.command.Command;
import com.codepilot.memory.v2.api.*;
import com.codepilot.memory.v2.maintenance.MaintenanceConfirmation;
import com.codepilot.memory.v2.maintenance.MaintenancePlan;
import com.codepilot.memory.v2.maintenance.MemoryMaintenanceService;
import com.codepilot.memory.v2.retrieval.PersistentLexicalIndex;
import com.codepilot.memory.v2.governance.LowSensitivityAuditQueryService;
import com.codepilot.memory.v2.maintenance.MemoryHealthService;
import com.codepilot.runtime.spi.CommandContribution;
import com.codepilot.runtime.spi.CommandContributor;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Exact, auditable Memory V2 management commands. Bulk clear is intentionally absent. */
public final class MemoryCommandContributor implements CommandContributor {
    private final MemoryService memory;
    private final ScopedMemoryStore stores;
    private final MemoryGovernanceService governance;
    private final LegacyMemoryMigrator migrator;
    private final MemoryMaintenanceService maintenance;
    private final PersistentLexicalIndex lexicalIndex;
    private final MemoryHealthService health;
    private final LowSensitivityAuditQueryService auditQuery;
    private volatile MaintenancePlan lastMaintenancePlan;

    public MemoryCommandContributor(MemoryService memory, ScopedMemoryStore stores) {
        this(memory, stores, null, null, null, null, null, null);
    }
    public MemoryCommandContributor(MemoryService memory, ScopedMemoryStore stores,
                                    MemoryGovernanceService governance) {
        this(memory, stores, governance, null, null, null, null, null);
    }
    public MemoryCommandContributor(MemoryService memory, ScopedMemoryStore stores,
                                    MemoryGovernanceService governance,
                                    LegacyMemoryMigrator migrator) {
        this(memory, stores, governance, migrator, null, null, null, null);
    }
    public MemoryCommandContributor(MemoryService memory, ScopedMemoryStore stores,
                                    MemoryGovernanceService governance,
                                    LegacyMemoryMigrator migrator,
                                    MemoryMaintenanceService maintenance) {
        this(memory, stores, governance, migrator, maintenance, null, null, null);
    }
    public MemoryCommandContributor(MemoryService memory, ScopedMemoryStore stores,
                                    MemoryGovernanceService governance,
                                    LegacyMemoryMigrator migrator,
                                    MemoryMaintenanceService maintenance,
                                    PersistentLexicalIndex lexicalIndex) {
        this(memory, stores, governance, migrator, maintenance, lexicalIndex, null, null);
    }
    public MemoryCommandContributor(MemoryService memory, ScopedMemoryStore stores,
                                    MemoryGovernanceService governance,
                                    LegacyMemoryMigrator migrator,
                                    MemoryMaintenanceService maintenance,
                                    PersistentLexicalIndex lexicalIndex,
                                    MemoryHealthService health,
                                    LowSensitivityAuditQueryService auditQuery) {
        this.memory = java.util.Objects.requireNonNull(memory);
        this.stores = java.util.Objects.requireNonNull(stores);
        this.governance = governance;
        this.migrator = migrator;
        this.maintenance = maintenance;
        this.lexicalIndex = lexicalIndex;
        this.health = health;
        this.auditQuery = auditQuery;
    }
    @Override public String id() { return "memory-v2"; }
    @Override public int order() { return 150; }
    @Override public List<CommandContribution> commands() {
        var command = new Command("memory", "Inspect and govern Memory V2",
                new String[0], Command.CommandType.LOCAL, false);
        return List.of(new CommandContribution(command, context -> execute(context.args())));
    }

    String execute(String arguments) {
        String input = arguments == null ? "" : arguments.strip();
        String[] head = input.isBlank() ? new String[]{"list"} : input.split("\\s+", 2);
        try {
            return switch (head[0].toLowerCase(java.util.Locale.ROOT)) {
                case "status" -> status();
                case "list" -> list();
                case "candidates" -> candidates();
                case "show" -> show(requiredTail(head));
                case "confirm" -> confirm(requiredTail(head));
                case "retract" -> retract(requiredTail(head));
                case "correct" -> correct(requiredTail(head));
                case "rebuild", "rebuild-index" -> rebuild(head.length == 2 ? head[1] : "");
                case "delete-session", "forget-session" -> deleteSession(requiredTail(head));
                case "migrate" -> migrate(head.length == 2 ? head[1] : "--dry-run");
                case "migrate-rollback" -> rollbackMigration(requiredTail(head));
                case "maintenance" -> maintenance(head.length == 2 ? head[1] : "--dry-run");
                case "merge" -> merge(requiredTail(head));
                case "restore" -> restore(requiredTail(head));
                case "audit" -> audit(head.length == 2 ? head[1] : "20");
                default -> usage();
            };
        } catch (Exception failure) {
            return "Memory command failed: " + com.codepilot.security.SensitiveText.error(failure);
        }
    }

    private String status() throws Exception {
        var page = memory.inspect(new MemoryFilter("", Set.of(), Set.of(), Set.of(), 200, ""));
        String operational = health == null ? "unavailable" : health.snapshot().status().name().toLowerCase(java.util.Locale.ROOT);
        return "Memory V2 status: mode=" + (governance == null ? "read-only" : "active")
                + ", health=" + operational
                + ", visibleRecords=" + page.items().size()
                + ", more=" + (!page.nextCursor().isBlank()) + ".";
    }

    private String audit(String value) throws Exception {
        if (auditQuery == null) throw new IllegalStateException("memory audit query is unavailable");
        int limit = Integer.parseInt(value.strip());
        var page = auditQuery.query(new LowSensitivityAuditQueryService.AuditQuery(
                Set.of(), Set.of(), null, null, limit, ""));
        if (page.entries().isEmpty()) return "No Memory V2 audit entries.";
        StringBuilder result = new StringBuilder("Memory V2 audit entries (" + page.entries().size() + "):\n");
        for (var entry : page.entries()) {
            result.append(entry.time()).append("  ").append(entry.operation()).append("  ")
                    .append(entry.outcome()).append("  target=").append(entry.targetFingerprint())
                    .append("  revision=").append(entry.beforeRevision()).append("->")
                    .append(entry.afterRevision()).append('\n');
        }
        return result.toString();
    }

    private String list() throws Exception {
        var page = memory.inspect(new MemoryFilter("", Set.of(), Set.of(), Set.of(), 200, ""));
        if (page.items().isEmpty()) return "No Memory V2 records.";
        var result = new StringBuilder("Memory V2 records (" + page.items().size() + "):\n");
        for (MemoryRecord record : page.items()) {
            result.append(record.id()).append("  ").append(record.status()).append("  ")
                    .append(record.scope()).append("  ").append(record.type()).append("  ")
                    .append(record.title()).append('\n');
        }
        if (!page.nextCursor().isBlank()) result.append("More records are available.\n");
        return result.toString();
    }

    private String candidates() throws Exception {
        var page = memory.inspect(new MemoryFilter("", Set.of(), Set.of(MemoryStatus.CANDIDATE),
                Set.of(), 200, ""));
        if (page.items().isEmpty()) return "No pending Memory V2 candidates.";
        var result = new StringBuilder("Pending Memory V2 candidates (" + page.items().size() + "):\n");
        for (MemoryRecord record : page.items()) {
            result.append(record.id()).append("  ").append(record.scope()).append("  ")
                    .append(record.type()).append("  ").append(record.title()).append('\n');
        }
        return result.toString();
    }

    private String show(String value) throws Exception {
        UUID id = UUID.fromString(value.strip());
        var page = memory.inspect(new MemoryFilter("", Set.of(), Set.of(), Set.of(id), 1, ""));
        if (page.items().isEmpty()) return "Memory record not found.";
        MemoryRecord record = page.items().getFirst();
        return "ID: " + record.id() + "\nStatus: " + record.status() + "\nScope: " + record.scope()
                + "\nType: " + record.type() + "\nTitle: " + record.title()
                + "\nContent: " + record.content() + "\nRevision: " + record.revision()
                + "\nEvidence: " + record.evidenceSet().size();
    }

    private String confirm(String value) throws Exception {
        String[] parts = value.strip().split("\\s+");
        if (parts.length != 2 || !"--confirm".equals(parts[1])) {
            return "Usage: /memory confirm <id> --confirm";
        }
        UUID id = UUID.fromString(parts[0]);
        var result = memory.confirm(new MemoryService.ConfirmCommand(
                "command-confirm:" + id, id, null));
        return "Memory " + id + " is " + result.status() + ".";
    }

    private String retract(String value) throws Exception {
        String[] parts = value.strip().split("\\s+", 3);
        if (parts.length < 2 || !"--confirm".equals(parts[1])) {
            return "Usage: /memory retract <id> --confirm [reason]";
        }
        UUID id = UUID.fromString(parts[0]);
        String reason = parts.length == 3 ? parts[2] : "user-requested";
        var result = memory.retract(new MemoryService.RetractCommand(
                "command-retract:" + id + ":" + stableId(reason), id, reason,
                System.getProperty("user.name", "user"), true));
        return "Memory " + id + " is " + result.status() + ".";
    }

    private String correct(String value) throws Exception {
        String[] parts = value.split("\\s+", 3);
        if (parts.length != 3 || !"--confirm".equals(parts[1]) || !parts[2].contains("|")) {
            return "Usage: /memory correct <id> --confirm <title> | <replacement content>";
        }
        String[] replacement = parts[2].split("\\|", 2);
        UUID id = UUID.fromString(parts[0]);
        var result = memory.correct(new MemoryService.CorrectCommand(
                "command-correct:" + id + ":" + stableId(parts[2]), id,
                replacement[0].strip(), replacement[1].strip(), null));
        return "Replacement memory " + result.memoryId() + " is " + result.status() + ".";
    }

    private String rebuild(String value) throws Exception {
        if (governance == null) throw new IllegalStateException("memory is in read-only mode");
        if (!"--confirm".equals(value.strip())) {
            return "Usage: /memory rebuild --confirm";
        }
        stores.rebuildAll();
        if (lexicalIndex != null) lexicalIndex.rebuild(stores, java.time.Duration.ofSeconds(30));
        return "Memory V2 projections and lexical index rebuilt from the event stores.";
    }

    private String deleteSession(String value) throws Exception {
        if (governance == null) throw new IllegalStateException("memory is in read-only mode");
        String[] parts = value.strip().split("\\s+", 3);
        if (parts.length < 2 || !"--confirm".equals(parts[1])) {
            return "Usage: /memory delete-session <session-id> --confirm [reason]";
        }
        String reason = parts.length == 3 ? parts[2] : "user-requested";
        var result = governance.deleteSession(parts[0], System.getProperty("user.name", "user"),
                reason, true);
        return "Session memory deleted. Tombstone=" + result.tombstoneId()
                + ", evidenceRemoved=" + result.removedEvidenceIds().size()
                + ", jobsCancelled=" + result.cancelledJobs() + ".";
    }

    private String migrate(String value) {
        if (migrator == null) throw new IllegalStateException("legacy migration is unavailable");
        boolean apply = value.contains("--confirm");
        var report = apply ? migrator.importAll(true) : migrator.preview();
        String validation = report.validation().performed()
                ? ", validation=" + (report.validation().complete() ? "passed" : "failed")
                + ", verified=" + report.validation().verifiedImports()
                + ", conflicts=" + report.validation().conflicts()
                + ", recallFailures=" + report.validation().recallFailures()
                : "";
        return (apply ? "Imported" : "Dry-run") + " legacy memories: discovered=" + report.discovered()
                + ", imported=" + report.importedMemoryIds().size()
                + ", rejected=" + report.rejected().size()
                + ", failures=" + report.failures().size() + validation
                + (report.receiptId().isBlank() ? "" : ", receipt=" + report.receiptId()) + ".";
    }

    private String rollbackMigration(String value) {
        if (migrator == null) throw new IllegalStateException("legacy migration is unavailable");
        String[] parts = value.strip().split("\\s+", 3);
        if (parts.length < 2 || !"--confirm".equals(parts[1])) {
            return "Usage: /memory migrate-rollback <receipt-id> --confirm [reason]";
        }
        String reason = parts.length == 3 ? parts[2] : "migration-rollback";
        var report = migrator.rollback(parts[0], System.getProperty("user.name", "user"),
                reason, true);
        return "Migration rollback " + (report.complete() ? "completed" : "incomplete")
                + ": receipt=" + report.receiptId()
                + ", retracted=" + report.retractedMemoryIds().size()
                + ", failures=" + report.failures().size() + ".";
    }

    private String maintenance(String value) throws Exception {
        if (maintenance == null) throw new IllegalStateException("memory maintenance is unavailable in read-only mode");
        if ("--dry-run".equals(value.strip())) {
            MaintenancePlan plan = maintenance.planArchive();
            lastMaintenancePlan = plan;
            return "Memory maintenance plan: id=" + plan.planId()
                    + ", policy=" + plan.policyVersion()
                    + ", asOf=" + plan.asOf()
                    + ", archiveActions=" + plan.actionCount() + ".";
        }
        String[] parts = value.strip().split("\\s+", 3);
        if (parts.length < 2 || !"--confirm".equals(parts[1])) {
            return "Usage: /memory maintenance <plan-id> --confirm [reason]";
        }
        MaintenancePlan plan = lastMaintenancePlan;
        if (plan == null || !plan.planId().equals(parts[0])) {
            throw new IllegalStateException("maintenance plan is unavailable; run /memory maintenance --dry-run again");
        }
        String reason = parts.length == 3 ? parts[2] : "scheduled-lifecycle-maintenance";
        var result = maintenance.executeArchive(plan, new MaintenanceConfirmation(plan.planId(),
                System.getProperty("user.name", "user"), reason, true));
        return "Memory maintenance completed: plan=" + result.planId()
                + ", archived=" + result.actions().size() + ".";
    }

    private String restore(String value) throws Exception {
        if (maintenance == null) throw new IllegalStateException("memory maintenance is unavailable in read-only mode");
        String[] parts = value.strip().split("\\s+", 4);
        if (parts.length < 3 || !"--confirm".equals(parts[2])) {
            return "Usage: /memory restore <id> <expected-revision> --confirm [reason]";
        }
        UUID id = UUID.fromString(parts[0]);
        long revision = Long.parseLong(parts[1]);
        String reason = parts.length == 4 ? parts[3] : "user-requested-restore";
        String operationId = "command-restore:" + id + ":" + revision + ":" + stableId(reason);
        var result = maintenance.restore(new MemoryMaintenanceService.RestoreCommand(operationId,
                id, revision, System.getProperty("user.name", "user"), reason, true));
        return "Memory " + result.memoryId() + " restored at revision " + result.revision() + ".";
    }

    private String merge(String value) throws Exception {
        if (maintenance == null) throw new IllegalStateException("memory maintenance is unavailable in read-only mode");
        String[] command = value.strip().split("\\s+", 3);
        Set<UUID> ids = java.util.Arrays.stream(command[0].split(","))
                .map(String::strip).filter(part -> !part.isBlank()).map(UUID::fromString)
                .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
        var plan = maintenance.planMerge(ids);
        if (command.length == 2 && "--dry-run".equals(command[1])) {
            return "Memory merge plan: id=" + plan.planId() + ", sources="
                    + plan.sourceMemoryIds().size() + ", retainedEvidence="
                    + plan.retainedEvidenceIds().size() + ".";
        }
        if (command.length < 3 || !"--confirm".equals(command[1]) || !command[2].contains("|")) {
            return "Usage: /memory merge <id1,id2,...> --dry-run | --confirm <title> | <content>";
        }
        String[] replacement = command[2].split("\\|", 2);
        var result = maintenance.executeMerge(plan, new MemoryMaintenanceService.MergeCommand(
                plan.planId(), replacement[0].strip(), replacement[1].strip(),
                System.getProperty("user.name", "user"), "user-confirmed-merge", true));
        return "Memory merge completed: id=" + result.mergedMemoryId() + ", sources="
                + result.sourceMemoryIds().size() + ", retainedEvidence="
                + result.retainedEvidenceIds().size() + ".";
    }

    private static String requiredTail(String[] head) {
        if (head.length != 2 || head[1].isBlank()) throw new IllegalArgumentException("command argument is required");
        return head[1];
    }
    private static String usage() {
        return "Usage: /memory [status|audit [limit]|list|candidates|show <id>|confirm <id> --confirm|retract <id> --confirm [reason]|correct <id> --confirm <title> | <content>|rebuild --confirm|delete-session <id> --confirm [reason]|migrate --dry-run|migrate --confirm|migrate-rollback <receipt> --confirm [reason]|maintenance --dry-run|maintenance <plan> --confirm [reason]|merge <id1,id2,...> --dry-run|merge <id1,id2,...> --confirm <title> | <content>|restore <id> <revision> --confirm [reason]]";
    }
    private static String stableId(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }
}
