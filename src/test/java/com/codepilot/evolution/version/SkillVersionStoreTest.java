package com.codepilot.evolution.version;

import com.codepilot.evolution.synthesis.FactualStep;
import com.codepilot.evolution.synthesis.SkillArtifact;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

public class SkillVersionStoreTest {
    @TempDir Path tempDir;

    @Test
    void normalizedContentIsAddressedAndCommittedVersionCannotBeChanged() throws Exception {
        var store = new SkillVersionStore(tempDir);
        var unix = artifact("line one\nline two\n");
        var windows = artifact("line one\r\nline two\r\n");
        var first = store.saveBaby(unix);
        var second = store.saveBaby(windows);
        assertEquals(first.id(), second.id());
        assertEquals(1, store.manifest("inspect-config").baby().size());

        Files.writeString(first.directory().resolve("SKILL.md"), "tampered");
        assertThrows(IllegalStateException.class, () -> store.saveBaby(unix));
    }

    @Test
    void manifestAndAuditLogsRoundTrip() throws Exception {
        var store = new SkillVersionStore(tempDir);
        var version = store.saveBaby(artifact("body"));
        store.writeManifest(new SkillLifecycleManifest("inspect-config", version.id(), null,
                List.of(), version.id(), false, List.of("atom-a")));
        store.appendDecision(new SkillDecision(1, "promote", "inspect-config", version.id(), "user", "reviewed"));
        store.appendEvaluation(new SkillEvaluationRecord(2, "inspect-config", version.id(), Map.of("ok", true), 1));
        assertEquals(version.id(), store.manifest("inspect-config").main());
        assertEquals(1, store.decisions("inspect-config").size());
        assertTrue(Files.isRegularFile(tempDir.resolve("inspect-config/evaluations.jsonl")));
    }

    @Test
    void concurrentStoresSerializeWritesAndRecoverStaleTemporaryVersion() throws Exception {
        Path stale = tempDir.resolve("inspect-config/versions/.dead.tmp-crash");
        Files.createDirectories(stale);
        Files.writeString(stale.resolve("partial"), "partial");
        var first = new SkillVersionStore(tempDir);
        var second = new SkillVersionStore(tempDir);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> first.saveBaby(artifact("one")));
            var b = pool.submit(() -> second.saveBaby(artifact("two")));
            a.get(); b.get();
        }
        assertFalse(Files.exists(stale));
        assertEquals(2, first.manifest("inspect-config").baby().size());
    }

    @Test
    void concurrentManifestUpdatesPreserveIndependentStateChanges() throws Exception {
        var store = new SkillVersionStore(tempDir.resolve("atomic-manifest"));
        var main = store.saveBaby(artifact("main"));
        var pinned = store.saveBaby(artifact("pinned"));
        var reviewA = new com.codepilot.evolution.review.SkillReviewService(
                new com.codepilot.evolution.candidate.CandidateStore(tempDir.resolve("atomic-a")), store);
        var reviewB = new com.codepilot.evolution.review.SkillReviewService(
                new com.codepilot.evolution.candidate.CandidateStore(tempDir.resolve("atomic-b")), store);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var promote = pool.submit(() -> {
                reviewA.promote("inspect-config", main.id(),
                        com.codepilot.evolution.review.SkillReviewService.Target.MAIN,
                        true, "test", "concurrent promote");
                return null;
            });
            var pin = pool.submit(() -> {
                reviewB.pin("inspect-config", pinned.id(), true, "test");
                return null;
            });
            promote.get(); pin.get();
        }
        var manifest = store.manifest("inspect-config");
        assertEquals(main.id(), manifest.main());
        assertEquals(pinned.id(), manifest.pinned());
    }

    public static SkillArtifact artifact(String body) {
        return new SkillArtifact("inspect-config", "inspect config safely", "inline", List.of("ReadFile"),
                body, Map.of("notes.md", "facts"), Map.of("verify.cmd", "echo verify"),
                List.of(new FactualStep("Observed read", List.of(1L))), List.of("atom-a"), List.of(0L, 1L));
    }
}
