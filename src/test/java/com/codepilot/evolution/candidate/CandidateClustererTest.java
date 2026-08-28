package com.codepilot.evolution.candidate;

import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.evolution.atom.TrajectoryAtom;
import com.codepilot.evolution.atom.OutcomeSignals;
import com.codepilot.skill.provider.SkillDescriptor;
import com.codepilot.skill.provider.SkillVersionRef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class CandidateClustererTest {
    @TempDir Path tempDir;
    private final SkillEvolutionConfig config =
            new SkillEvolutionConfig(true, false, false, false, 2, 7, 10, 0.2);

    @Test
    void reusesActiveSkillBeforeNewBabyAndAppliesThresholds() throws Exception {
        var store = new CandidateStore(tempDir);
        var clusterer = new CandidateClusterer();
        var active = new SkillDescriptor("login-fix", "fix login errors", "inline",
                List.of(), "project", new SkillVersionRef("a".repeat(64)));
        var atom = atom("a", "fix login error");
        var reused = clusterer.route(atom, contribution(atom, 9), List.of(active), store, config);
        assertFalse(reused.changed());
        assertTrue(reused.decision().selectedCandidateId().startsWith("active:"));

        var low = atom("b", "write release notes");
        assertFalse(clusterer.route(low, contribution(low, 6), List.of(), store, config).changed());
        assertTrue(store.list().isEmpty());
    }

    @Test
    void similarBabiesMergePromoteAndRepeatedAtomIsIdempotent() throws Exception {
        var store = new CandidateStore(tempDir);
        var clusterer = new CandidateClusterer();
        var first = atom("a", "修复 登录 错误");
        var created = clusterer.route(first, contribution(first, 8), List.of(), store, config);
        assertEquals(CandidateStatus.BABY, created.candidate().status());
        var second = atom("b", "解决 登录 异常");
        var merged = clusterer.route(second, contribution(second, 3), List.of(), store, config);
        assertEquals(created.candidate().id(), merged.candidate().id());
        assertEquals(CandidateStatus.READY_FOR_REVIEW, merged.candidate().status());
        assertEquals(11, merged.candidate().cumulativeScore());
        assertFalse(clusterer.route(second, contribution(second, 3), List.of(), store, config).changed());
        assertEquals(1, store.list().size());
    }

    @Test
    void independentStoreInstancesSerializeCandidateRouting() throws Exception {
        var one = new CandidateStore(tempDir);
        var two = new CandidateStore(tempDir);
        var clusterer = new CandidateClusterer();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = atom("a", "fix login error");
            var b = atom("b", "fix login failure");
            var f1 = pool.submit(() -> clusterer.route(a, contribution(a, 7), List.of(), one, config));
            var f2 = pool.submit(() -> clusterer.route(b, contribution(b, 7), List.of(), two, config));
            f1.get(); f2.get();
        }
        var reloaded = new CandidateStore(tempDir);
        assertEquals(1, reloaded.list().size());
        assertEquals(14, reloaded.list().getFirst().cumulativeScore());
    }

    private static TrajectoryAtom atom(String id, String intent) {
        return new TrajectoryAtom(id, "s", 1, 2, intent, intent, List.of(), List.of(),
                OutcomeSignals.success(), List.of(1L));
    }
    private static SkillContribution contribution(TrajectoryAtom atom, int score) {
        return new SkillContribution(atom.id(), atom.intent(), score, "test");
    }
}
