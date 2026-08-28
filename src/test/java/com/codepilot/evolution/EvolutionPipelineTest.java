package com.codepilot.evolution;

import com.codepilot.evolution.atom.AtomStore;
import com.codepilot.evolution.atom.RuleBasedAtomizerProvider;
import com.codepilot.evolution.candidate.CandidateStore;
import com.codepilot.evolution.trajectory.TrajectorySource;
import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.InMemorySessionEventLog;
import com.codepilot.session.event.SessionEventRecorder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class EvolutionPipelineTest {
    @TempDir Path tempDir;

    @Test
    void endedSessionBecomesSanitizedAtomAndCandidate() throws Exception {
        var source = source("fix login token=super-secret-value");
        var atomStore = new AtomStore(tempDir.resolve("atoms.jsonl"));
        var candidateStore = new CandidateStore(tempDir.resolve("candidates"));
        var pipeline = new EvolutionPipeline(enabled(), new RuleBasedAtomizerProvider(),
                atomStore, candidateStore, null);

        var result = pipeline.process(source, List.of());

        assertEquals(1, result.atoms().size());
        assertEquals(1, candidateStore.list().size());
        assertTrue(result.redactionHits() > 0);
        assertFalse(result.atoms().getFirst().intent().contains("super-secret-value"));
        assertFalse(candidateStore.list().getFirst().description().contains("super-secret-value"));
        assertEquals(1, atomStore.list().size());
    }

    @Test
    void disabledEvolutionCreatesNoFiles() throws Exception {
        Path atomsPath = tempDir.resolve("disabled-atoms.jsonl");
        Path candidatesPath = tempDir.resolve("disabled-candidates");
        var pipeline = new EvolutionPipeline(SkillEvolutionConfig.defaults(),
                new RuleBasedAtomizerProvider(), new AtomStore(atomsPath),
                new CandidateStore(candidatesPath), null);

        assertThrows(IllegalStateException.class, () -> pipeline.process(source("fix login"), List.of()));
        assertFalse(Files.exists(atomsPath));
        assertFalse(Files.exists(candidatesPath));
    }

    private static TrajectorySource.Selection source(String message) throws Exception {
        var log = new InMemorySessionEventLog("session-e2e");
        var recorder = new SessionEventRecorder(log);
        recorder.userMessage(message);
        recorder.record(EventTypes.SESSION_ENDED, false, Map.of());
        return new TrajectorySource().select(log.sessionId(), log.events(), false);
    }

    private static SkillEvolutionConfig enabled() {
        return new SkillEvolutionConfig(true, false, false, false, 3, 7, 10, 0.2);
    }
}
