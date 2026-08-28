package com.codepilot.evolution.bridge;

import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.evolution.atom.AtomStore;
import com.codepilot.evolution.candidate.CandidateStatus;
import com.codepilot.evolution.candidate.CandidateStore;
import com.codepilot.evolution.candidate.SkillCandidate;
import com.codepilot.evolution.candidate.SkillContribution;
import com.codepilot.memory.v2.outbox.ProcedureCandidate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemoryProcedureCandidateBridgeTest {
    @TempDir Path temporary;

    @Test
    void persistsAtomAndCandidateBeforeReturningStableReceiptAcrossRestart() throws Exception {
        Path atomPath = temporary.resolve("atoms/atoms.jsonl");
        Path candidatePath = temporary.resolve("candidates");
        Path governancePath = temporary.resolve("governance/memory-procedures.jsonl");
        var bridge = new MemoryProcedureCandidateBridge(enabledConfig(),
                new AtomStore(atomPath), new CandidateStore(candidatePath), governancePath);

        String first = bridge.persist(candidate("procedure-1", "session-1"),
                candidate("procedure-1", "session-1").idempotencyKey());

        var restarted = new MemoryProcedureCandidateBridge(enabledConfig(),
                new AtomStore(atomPath), new CandidateStore(candidatePath), governancePath);
        String second = restarted.persist(candidate("procedure-1", "session-1"),
                candidate("procedure-1", "session-1").idempotencyKey());

        assertEquals(first, second);
        assertEquals(1, new AtomStore(atomPath).list().size());
        assertEquals(1, new CandidateStore(candidatePath).list().size());
        assertEquals(1, restarted.governanceEvents().stream()
                .filter(event -> event.type().equals("RECEIVED")).count());
    }

    @Test
    void sourceDeletionRemovesOnlyMatchingContributionAndIsDurablyIdempotent() throws Exception {
        Path atomPath = temporary.resolve("atoms.jsonl");
        Path candidatePath = temporary.resolve("candidates");
        Path governancePath = temporary.resolve("governance.jsonl");
        var store = new CandidateStore(candidatePath);
        var bridge = new MemoryProcedureCandidateBridge(enabledConfig(),
                new AtomStore(atomPath), store, governancePath);
        ProcedureCandidate procedure = candidate("procedure-1", "session-1");
        String receipt = bridge.persist(procedure, procedure.idempotencyKey());
        SkillCandidate persisted = store.list().getFirst();
        var contributions = new ArrayList<>(persisted.contributions());
        contributions.add(new SkillContribution("independent-atom", "independent evidence", 5,
                "separate Session evidence"));
        store.save(new SkillCandidate(persisted.id(), persisted.name(), persisted.description(),
                CandidateStatus.READY_FOR_REVIEW, persisted.cumulativeScore() + 5, contributions));

        String first = bridge.retractSource(procedure, receipt, "test", "session-deleted");
        String second = new MemoryProcedureCandidateBridge(enabledConfig(),
                new AtomStore(atomPath), new CandidateStore(candidatePath), governancePath)
                .retractSource(procedure, receipt, "test", "session-deleted");

        assertEquals(first, second);
        SkillCandidate remaining = new CandidateStore(candidatePath).get(persisted.id());
        assertEquals(List.of("independent-atom"), remaining.contributions().stream()
                .map(SkillContribution::atomId).toList());
        assertEquals(5, remaining.cumulativeScore());
        assertEquals(1, bridge.governanceEvents().stream()
                .filter(event -> event.type().equals("SOURCE_DELETED")).count());
        assertTrue(bridge.governanceEvents().stream()
                .filter(event -> event.type().equals("SOURCE_DELETED"))
                .allMatch(MemoryProcedureCandidateBridge.GovernanceEvent::independentEvidenceRetained));
    }

    @Test
    void disabledAndOptedOutConsumersRejectDeliveryWithoutWritingTruthSources() throws Exception {
        var disabledAtoms = new AtomStore(temporary.resolve("disabled-atoms.jsonl"));
        var disabled = new MemoryProcedureCandidateBridge(SkillEvolutionConfig.defaults(),
                disabledAtoms, new CandidateStore(temporary.resolve("disabled-candidates")),
                temporary.resolve("disabled-governance.jsonl"));
        ProcedureCandidate procedure = candidate("disabled", "session-1");
        assertFalse(disabled.deliveryEnabled());
        assertThrows(IllegalStateException.class,
                () -> disabled.persist(procedure, procedure.idempotencyKey()));
        assertTrue(disabledAtoms.list().isEmpty());

        var optedOutAtoms = new AtomStore(temporary.resolve("opted-out-atoms.jsonl"));
        var optedOut = new MemoryProcedureCandidateBridge(optedOutConfig(), optedOutAtoms,
                new CandidateStore(temporary.resolve("opted-out-candidates")),
                temporary.resolve("opted-out-governance.jsonl"));
        assertFalse(optedOut.deliveryEnabled());
        assertThrows(IllegalStateException.class,
                () -> optedOut.persist(procedure, procedure.idempotencyKey()));
        assertTrue(optedOutAtoms.list().isEmpty());
    }

    private static ProcedureCandidate candidate(String id, String sessionId) {
        return new ProcedureCandidate(id, sessionId, "profile:test:project:one",
                "extractor-v1", "evidence-hash", List.of(3L, 5L),
                "Inspect repository state before selecting a tool",
                "repository maintenance", "Stop when repository state cannot be verified");
    }

    private static SkillEvolutionConfig enabledConfig() {
        return new SkillEvolutionConfig(true, false, false, false,
                3, 7, 10, 0.2);
    }

    private static SkillEvolutionConfig optedOutConfig() {
        return new SkillEvolutionConfig(true, false, false, false,
                3, 7, 10, 0.2, 1, Duration.ofSeconds(1), 30,
                10, Duration.ofDays(7), true, false);
    }
}
