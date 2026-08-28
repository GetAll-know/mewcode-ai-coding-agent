package com.mewcode.evolution.review;

import com.mewcode.evolution.EvolutionPipeline;
import com.mewcode.evolution.SkillEvolutionConfig;
import com.mewcode.evolution.atom.AtomStore;
import com.mewcode.evolution.atom.RuleBasedAtomizerProvider;
import com.mewcode.evolution.candidate.CandidateStore;
import com.mewcode.evolution.synthesis.RuleBasedSkillSynthesizer;
import com.mewcode.evolution.trajectory.TrajectorySource;
import com.mewcode.evolution.version.SkillVersionStore;
import com.mewcode.session.event.InMemorySessionEventLog;
import com.mewcode.session.event.SessionEventRecorder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class SkillRegenerationServiceTest {
    @TempDir Path temp;

    @Test
    void requiresConfirmationPassesSanitizedReasonAndAuditsImmutableVersion() throws Exception {
        var log = new InMemorySessionEventLog("regeneration-session");
        var recorder = new SessionEventRecorder(log);
        recorder.userMessage("inspect config");
        recorder.toolCall("call", "ReadFile", Map.of("path", "config.yaml"));
        recorder.toolResult("call", "ReadFile", "ok", false, 1);
        recorder.sessionEnded("completed");

        var config = new SkillEvolutionConfig(true, false, false, false, 3, 7, 7, 0.2);
        var atoms = new AtomStore(temp.resolve("atoms.jsonl"));
        var candidates = new CandidateStore(temp.resolve("candidates"));
        var result = new EvolutionPipeline(config, new RuleBasedAtomizerProvider(), atoms, candidates, null)
                .process(new TrajectorySource().select(log.sessionId(), log.events(), false), List.of());
        var candidate = result.candidates().getFirst().candidate();
        var versions = new SkillVersionStore(temp.resolve("versions"));
        var capturedReason = new AtomicReference<String>();
        var service = new SkillRegenerationService(config, candidates, atoms, versions, context -> {
            capturedReason.set(context.reviewReason());
            return new RuleBasedSkillSynthesizer().synthesize(context);
        }, "f".repeat(64), ignored -> log.events(), () -> List.of("ReadFile"));

        assertThrows(SecurityException.class, () -> service.regenerate(
                candidate.id(), "tighten steps", false, "reviewer"));
        var version = service.regenerate(candidate.id(),
                "tighten steps api_key=sk-1234567890abcdefghijkl", true, "reviewer");

        assertFalse(capturedReason.get().contains("sk-123"));
        assertEquals(version.id(), versions.manifest(version.skillName()).baby().getFirst());
        var decision = versions.decisions(version.skillName()).getLast();
        assertEquals("regenerate", decision.action());
        assertFalse(decision.reason().contains("sk-123"));
        assertEquals("reviewer", decision.actor());
    }
}
