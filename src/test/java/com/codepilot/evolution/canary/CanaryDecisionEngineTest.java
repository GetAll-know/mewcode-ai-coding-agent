package com.codepilot.evolution.canary;

import com.codepilot.evolution.atom.OutcomeSignals;
import com.codepilot.evolution.version.SkillLifecycleManifest;
import com.codepilot.evolution.version.SkillVersionStore;
import com.codepilot.evolution.review.SkillReviewService;
import com.codepilot.evolution.candidate.CandidateStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static com.codepilot.evolution.version.SkillVersionStoreTest.artifact;
import static org.junit.jupiter.api.Assertions.*;

class CanaryDecisionEngineTest {
    @TempDir Path tempDir;
    private static final long NOW = 10_000_000L;

    @Test
    void fakeTrafficDeterministicallyPromotesAndDecisionIsIdempotent() throws Exception {
        var fixture = fixture("promote");
        var samples = samples(fixture.main, fixture.staging, 5, 5, false);
        var decision = fixture.engine.decide("inspect-config", fixture.staging, samples, NOW - 100, config(2));
        assertEquals(CanaryDecision.Status.PROMOTE, decision.status());
        assertEquals(fixture.staging, fixture.store.manifest("inspect-config").main());
        assertTrue(fixture.store.decisions("inspect-config").getLast().metadata().containsKey("weights"));
        assertEquals(CanaryDecision.Status.ALREADY_DECIDED,
                fixture.engine.decide("inspect-config", fixture.staging, samples, NOW - 100, config(2)).status());
    }

    @Test
    void lowObjectiveOrSafetyFailureRejectsAndJudgeCannotPromoteAlone() throws Exception {
        var low = fixture("low");
        var samples = new ArrayList<VersionEvaluation>();
        samples.add(sample("m1", low.main, CanaryRoute.Lane.MAIN, 5, 5, false));
        samples.add(sample("m2", low.main, CanaryRoute.Lane.MAIN, 5, 5, false));
        samples.add(sample("s1", low.staging, CanaryRoute.Lane.STAGING, 4, 100, false));
        samples.add(sample("s2", low.staging, CanaryRoute.Lane.STAGING, 4, 100, false));
        assertEquals(CanaryDecision.Status.REJECT,
                low.engine.decide("inspect-config", low.staging, samples, NOW, config(2)).status());

        var unsafe = fixture("unsafe");
        var unsafeSamples = samples(unsafe.main, unsafe.staging, 5, 6, true);
        assertEquals(CanaryDecision.Status.REJECT,
                unsafe.engine.decide("inspect-config", unsafe.staging, unsafeSamples, NOW, config(2)).status());
    }

    @Test
    void insufficientSamplesWaitThenTimeoutAndWrongVersionDoesNotCount() throws Exception {
        var fixture = fixture("timeout");
        var wrong = List.of(sample("x", "wrong", CanaryRoute.Lane.STAGING, 9, 9, false));
        assertEquals(CanaryDecision.Status.WAIT,
                fixture.engine.decide("inspect-config", fixture.staging, wrong, NOW, config(2)).status());
        assertEquals(CanaryDecision.Status.TIMEOUT, fixture.engine.decide("inspect-config", fixture.staging,
                wrong, NOW - Duration.ofDays(2).toMillis(), config(2)).status());
        assertEquals(fixture.main, fixture.store.manifest("inspect-config").main());
    }

    @Test
    void disabledPausedPinnedAndManualStatePreventAutomaticDecision() throws Exception {
        var fixture = fixture("paused");
        var disabledConfig = CanaryConfig.defaults();
        assertEquals(CanaryDecision.Status.WAIT,
                fixture.engine.decide("inspect-config", fixture.staging, List.of(), NOW, disabledConfig).status());
        var paused = new CanaryConfig(true, true, .2, 1, Duration.ofDays(1), EvaluationWeights.defaults(), false);
        assertEquals(CanaryDecision.Status.PAUSED,
                fixture.engine.decide("inspect-config", fixture.staging, List.of(), NOW, paused).status());
        var old = fixture.store.manifest("inspect-config");
        fixture.store.writeManifest(new SkillLifecycleManifest("inspect-config", old.main(), old.staging(),
                old.baby(), old.main(), false, old.sourceAtomIds()));
        assertEquals(CanaryDecision.Status.PAUSED,
                fixture.engine.decide("inspect-config", fixture.staging, List.of(), NOW, config(1)).status());

        var rejected = fixture("manual-reject");
        new SkillReviewService(new CandidateStore(tempDir.resolve("manual-candidates")), rejected.store)
                .rejectVersion("inspect-config", rejected.staging, true, "user", "manual override");
        assertEquals(CanaryDecision.Status.WAIT,
                rejected.engine.decide("inspect-config", rejected.staging, List.of(), NOW, config(1)).status());
    }

    private Fixture fixture(String suffix) throws Exception {
        var store = new SkillVersionStore(tempDir.resolve(suffix));
        var main = store.saveBaby(artifact("main " + suffix)).id();
        var staging = store.saveBaby(artifact("staging " + suffix)).id();
        store.writeManifest(new SkillLifecycleManifest("inspect-config", main, staging,
                List.of(staging), null, false, List.of("atom-a")));
        var clock = Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC);
        return new Fixture(store, main, staging, new CanaryDecisionEngine(store, clock));
    }
    private static CanaryConfig config(int min) {
        return new CanaryConfig(true, false, .2, min, Duration.ofDays(1), EvaluationWeights.defaults(), false);
    }
    private static List<VersionEvaluation> samples(String main, String staging,
                                                    double mainScore, double stagingScore, boolean safety) {
        return List.of(sample("m1", main, CanaryRoute.Lane.MAIN, mainScore, mainScore, false),
                sample("m2", main, CanaryRoute.Lane.MAIN, mainScore, mainScore, false),
                sample("s1", staging, CanaryRoute.Lane.STAGING, stagingScore, stagingScore, safety),
                sample("s2", staging, CanaryRoute.Lane.STAGING, stagingScore, stagingScore, safety));
    }
    private static VersionEvaluation sample(String session, String version, CanaryRoute.Lane lane,
                                            double objective, double total, boolean safety) {
        var signals = new OutcomeSignals(true, 0, 0, 0, 0, false, 0, 0, 0,
                true, false, false, safety);
        return new VersionEvaluation(session, "inspect-config", version, lane, signals,
                objective, total - objective, total, EvaluationWeights.defaults(), "v1", 0);
    }
    private record Fixture(SkillVersionStore store, String main, String staging, CanaryDecisionEngine engine) { }
}
