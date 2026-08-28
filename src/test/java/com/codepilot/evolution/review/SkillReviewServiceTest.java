package com.codepilot.evolution.review;

import com.codepilot.evolution.candidate.CandidateStatus;
import com.codepilot.evolution.candidate.CandidateStore;
import com.codepilot.evolution.candidate.SkillCandidate;
import com.codepilot.evolution.candidate.SkillContribution;
import com.codepilot.evolution.version.SkillVersionStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static com.codepilot.evolution.version.SkillVersionStoreTest.artifact;
import static org.junit.jupiter.api.Assertions.*;

class SkillReviewServiceTest {
    @TempDir Path tempDir;

    @Test
    void reviewWritesRequireConfirmationAndAreAuditable() throws Exception {
        var candidates = new CandidateStore(tempDir.resolve("candidates"));
        candidates.save(new SkillCandidate("candidate", "inspect-config", "d", CandidateStatus.READY_FOR_REVIEW,
                10, List.of(new SkillContribution("atom-a", "inspect", 10, "test"))));
        var versions = new SkillVersionStore(tempDir.resolve("skills"));
        var first = versions.saveBaby(artifact("old"));
        var second = versions.saveBaby(artifact("new"));
        var bus = new com.codepilot.runtime.plugin.RuntimeEventBus();
        var emitted = new java.util.concurrent.CopyOnWriteArrayList<com.codepilot.telemetry.EvolutionRuntimeEvent>();
        bus.subscribe(com.codepilot.telemetry.EvolutionRuntimeEvent.class, emitted::add);
        var review = new SkillReviewService(candidates, versions, bus);

        assertThrows(SecurityException.class, () -> review.promote("inspect-config", first.id(),
                SkillReviewService.Target.MAIN, false, "user", "not confirmed"));
        assertTrue(review.diff("inspect-config", first.id(), second.id()).contains("-old"));
        review.promote("inspect-config", first.id(), SkillReviewService.Target.MAIN, true, "user", "reviewed");
        review.promote("inspect-config", second.id(), SkillReviewService.Target.STAGING, true, "user", "canary");
        review.pin("inspect-config", first.id(), true, "user");
        review.disable("inspect-config", true, true, "user");

        var manifest = versions.manifest("inspect-config");
        assertEquals(first.id(), manifest.main());
        assertEquals(second.id(), manifest.staging());
        assertEquals(first.id(), manifest.pinned());
        assertTrue(manifest.disabled());
        assertEquals(4, review.history("inspect-config").size());
        review.rejectCandidate("candidate", true, "user", "too narrow");
        assertEquals(CandidateStatus.REJECTED, candidates.get("candidate").status());
        review.rollback("inspect-config", first.id(), true, "user");
        assertTrue(emitted.stream().anyMatch(event -> "review".equals(event.phase())
                && "promote-main".equals(event.status())));
        assertTrue(emitted.stream().anyMatch(event -> "review".equals(event.phase())
                && "rollback".equals(event.status())));
    }
}
