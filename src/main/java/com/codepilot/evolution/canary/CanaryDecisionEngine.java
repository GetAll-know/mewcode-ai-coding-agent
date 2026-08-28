package com.codepilot.evolution.canary;

import com.codepilot.evolution.version.SkillDecision;
import com.codepilot.evolution.version.SkillLifecycleManifest;
import com.codepilot.evolution.version.SkillVersionStore;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import com.codepilot.runtime.plugin.RuntimeEventBus;
import com.codepilot.telemetry.CanaryRuntimeEvent;

public final class CanaryDecisionEngine {
    private final SkillVersionStore store;
    private final Clock clock;
    private final RuntimeEventBus events;
    public CanaryDecisionEngine(SkillVersionStore store) { this(store, Clock.systemUTC(), null); }
    public CanaryDecisionEngine(SkillVersionStore store, RuntimeEventBus events) {
        this(store, Clock.systemUTC(), events);
    }
    CanaryDecisionEngine(SkillVersionStore store, Clock clock) { this(store, clock, null); }
    CanaryDecisionEngine(SkillVersionStore store, Clock clock, RuntimeEventBus events) {
        this.store = store; this.clock = clock; this.events = events;
    }

    public synchronized CanaryDecision decide(String skillName, List<VersionEvaluation> samples,
                                               long startedAtMillis, CanaryConfig config) throws Exception {
        SkillLifecycleManifest manifest = store.manifest(skillName);
        return decide(skillName, manifest.staging(), samples, startedAtMillis, config);
    }

    public synchronized CanaryDecision decide(String skillName, String expectedStagingVersion,
                                               List<VersionEvaluation> samples,
                                               long startedAtMillis, CanaryConfig config) throws Exception {
        SkillLifecycleManifest manifest = store.manifest(skillName);
        String main = manifest.main(), staging = expectedStagingVersion;
        if (!config.enabled()) return result(CanaryDecision.Status.WAIT, skillName, main, staging,
                List.of(), List.of(), "automatic canary disabled");
        if (config.paused()) return result(CanaryDecision.Status.PAUSED, skillName, main, staging,
                List.of(), List.of(), "automatic decisions paused");
        if (manifest.disabled() || manifest.pinned() != null)
            return result(CanaryDecision.Status.PAUSED, skillName, main, staging,
                    List.of(), List.of(), "manual disable or pin overrides automation");
        boolean decided = staging != null && store.decisions(skillName).stream().anyMatch(d -> staging.equals(d.versionId())
                && d.action().matches("canary-(promote|reject|timeout)"));
        if (decided) return result(CanaryDecision.Status.ALREADY_DECIDED, skillName, main, staging,
                List.of(), List.of(), "staging version already decided");
        if (staging == null || main == null || !staging.equals(manifest.staging()))
            return result(CanaryDecision.Status.WAIT, skillName, main, staging,
                    List.of(), List.of(), "main/staging pair unavailable or changed");
        List<VersionEvaluation> mainSamples = samples.stream().filter(s -> skillName.equals(s.skillName())
                && main.equals(s.versionId()) && s.lane() == CanaryRoute.Lane.MAIN).toList();
        List<VersionEvaluation> stagingSamples = samples.stream().filter(s -> skillName.equals(s.skillName())
                && staging.equals(s.versionId()) && s.lane() == CanaryRoute.Lane.STAGING).toList();
        boolean enough = mainSamples.size() >= config.minSamplesPerLane()
                && stagingSamples.size() >= config.minSamplesPerLane();
        boolean expired = clock.millis() - startedAtMillis >= config.maxAge().toMillis();
        if (!enough) {
            if (!expired) return result(CanaryDecision.Status.WAIT, skillName, main, staging,
                    mainSamples, stagingSamples, "minimum samples not reached");
            updateManifest(manifest, main, null, ensureBaby(manifest.baby(), staging));
            audit(skillName, staging, "canary-timeout", "expired before minimum samples",
                    mainSamples, stagingSamples, config);
            publish(skillName, staging, "decision", "timeout");
            return result(CanaryDecision.Status.TIMEOUT, skillName, main, staging,
                    mainSamples, stagingSamples, "expired before minimum samples; main retained");
        }
        boolean safetyBlock = stagingSamples.stream().anyMatch(s -> s.signals().safetyFailure());
        double mainObjective = averageObjective(mainSamples), stagingObjective = averageObjective(stagingSamples);
        double mainTotal = averageTotal(mainSamples), stagingTotal = averageTotal(stagingSamples);
        if (!safetyBlock && stagingObjective >= mainObjective && stagingTotal >= mainTotal) {
            List<String> babies = new ArrayList<>(manifest.baby()); babies.remove(staging);
            updateManifest(manifest, staging, null, babies);
            audit(skillName, staging, "canary-promote", "sample and safety gates passed",
                    mainSamples, stagingSamples, config);
            publish(skillName, staging, "decision", "promote");
            return new CanaryDecision(CanaryDecision.Status.PROMOTE, skillName, main, staging,
                    mainSamples.size(), stagingSamples.size(), mainTotal, stagingTotal, "staging promoted");
        }
        List<String> babies = new ArrayList<>(manifest.baby()); babies.remove(staging);
        updateManifest(manifest, main, null, babies);
        audit(skillName, staging, "canary-reject", safetyBlock ? "serious safety failure" : "staging below main",
                mainSamples, stagingSamples, config);
        publish(skillName, staging, "decision", "reject");
        return new CanaryDecision(CanaryDecision.Status.REJECT, skillName, main, staging,
                mainSamples.size(), stagingSamples.size(), mainTotal, stagingTotal,
                safetyBlock ? "safety block" : "staging below main");
    }

    private void updateManifest(SkillLifecycleManifest old, String main, String staging, List<String> babies) throws Exception {
        store.writeManifest(new SkillLifecycleManifest(old.skillName(), main, staging, babies,
                old.pinned(), old.disabled(), old.sourceAtomIds()));
    }
    private void audit(String skill, String version, String action, String reason,
                       List<VersionEvaluation> main, List<VersionEvaluation> staging,
                       CanaryConfig config) throws Exception {
        var metadata = new java.util.LinkedHashMap<String, Object>();
        metadata.put("main_versions", main.stream().map(VersionEvaluation::versionId).distinct().toList());
        metadata.put("staging_versions", staging.stream().map(VersionEvaluation::versionId).distinct().toList());
        metadata.put("main_sessions", main.stream().map(VersionEvaluation::sessionId).toList());
        metadata.put("staging_sessions", staging.stream().map(VersionEvaluation::sessionId).toList());
        metadata.put("main_score", averageTotal(main)); metadata.put("staging_score", averageTotal(staging));
        metadata.put("weights", config.weights()); metadata.put("min_samples", config.minSamplesPerLane());
        store.appendDecision(new SkillDecision(clock.millis(), action, skill, version,
                "auto-canary", reason, metadata));
    }
    private static List<String> ensureBaby(List<String> old, String version) {
        var result = new ArrayList<>(old); if (!result.contains(version)) result.add(version); return result;
    }
    private static double averageObjective(List<VersionEvaluation> values) {
        return values.stream().mapToDouble(VersionEvaluation::objectiveScore).average().orElse(0);
    }
    private static double averageTotal(List<VersionEvaluation> values) {
        return values.stream().mapToDouble(VersionEvaluation::totalScore).average().orElse(0);
    }
    private static CanaryDecision result(CanaryDecision.Status status, String skill, String main, String staging,
                                         List<VersionEvaluation> a, List<VersionEvaluation> b, String reason) {
        return new CanaryDecision(status, skill, main, staging, a.size(), b.size(),
                averageTotal(a), averageTotal(b), reason);
    }
    private void publish(String skill, String version, String phase, String status) {
        if (events != null) events.publish(new CanaryRuntimeEvent(clock.millis(), skill, version, phase, status));
    }
}
