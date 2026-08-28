package com.codepilot.evolution.review;

import com.codepilot.evolution.candidate.CandidateStatus;
import com.codepilot.evolution.candidate.CandidateStore;
import com.codepilot.evolution.candidate.SkillCandidate;
import com.codepilot.evolution.synthesis.SkillArtifact;
import com.codepilot.evolution.version.SkillDecision;
import com.codepilot.evolution.version.SkillLifecycleManifest;
import com.codepilot.evolution.version.SkillVersionStore;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

/** Explicit-confirmation review operations over immutable version identifiers. */
public final class SkillReviewService {
    public enum Target { MAIN, STAGING }
    private final CandidateStore candidates;
    private final SkillVersionStore versions;
    private final Clock clock;
    private final com.codepilot.runtime.plugin.RuntimeEventBus events;

    public SkillReviewService(CandidateStore candidates, SkillVersionStore versions) {
        this(candidates, versions, Clock.systemUTC(), null);
    }
    SkillReviewService(CandidateStore candidates, SkillVersionStore versions, Clock clock) {
        this(candidates, versions, clock, null);
    }
    public SkillReviewService(CandidateStore candidates, SkillVersionStore versions,
                              com.codepilot.runtime.plugin.RuntimeEventBus events) {
        this(candidates, versions, Clock.systemUTC(), events);
    }
    SkillReviewService(CandidateStore candidates, SkillVersionStore versions, Clock clock,
                       com.codepilot.runtime.plugin.RuntimeEventBus events) {
        this.candidates = candidates; this.versions = versions; this.clock = clock; this.events = events;
    }

    public List<SkillCandidate> candidates() { return candidates.list(); }

    public String diff(String skillName, String leftVersion, String rightVersion) throws Exception {
        SkillArtifact left = versions.loadArtifact(skillName, leftVersion);
        SkillArtifact right = versions.loadArtifact(skillName, rightVersion);
        List<String> a = left.skillMarkdown().lines().toList();
        List<String> b = right.skillMarkdown().lines().toList();
        var result = new StringBuilder("--- ").append(leftVersion).append("\n+++ ").append(rightVersion).append('\n');
        int max = Math.max(a.size(), b.size());
        for (int i = 0; i < max; i++) {
            String before = i < a.size() ? a.get(i) : null;
            String after = i < b.size() ? b.get(i) : null;
            if (java.util.Objects.equals(before, after)) continue;
            if (before != null) result.append('-').append(before).append('\n');
            if (after != null) result.append('+').append(after).append('\n');
        }
        return result.toString();
    }

    public VersionReview inspect(String skillName, String versionId) throws Exception {
        SkillArtifact artifact = versions.loadArtifact(skillName, versionId);
        var risks = new ArrayList<String>();
        if (!artifact.scripts().isEmpty()) risks.add("contains-generated-scripts-not-executed");
        if (!artifact.allowedTools().isEmpty()) risks.add("uses-tools:" + String.join(",", artifact.allowedTools()));
        if (risks.isEmpty()) risks.add("no-declared-risk");
        return new VersionReview(skillName, versionId, artifact.sourceAtomIds(), artifact.sourceEventSeqs(),
                List.copyOf(risks), artifact.metadata().validation(), artifact.metadata().sourceHash(),
                artifact.metadata().synthesizer(), artifact.metadata().promptVersion(),
                artifact.metadata().ruleVersion());
    }

    public void promote(String skillName, String versionId, Target target,
                        boolean confirmed, String actor, String reason) throws Exception {
        requireConfirmation(confirmed, "promote");
        versions.loadArtifact(skillName, versionId);
        versions.updateManifest(skillName, old -> {
            List<String> baby = new ArrayList<>(old.baby()); baby.remove(versionId);
            String main = target == Target.MAIN ? versionId : old.main();
            String staging = target == Target.STAGING ? versionId : old.staging();
            return new SkillLifecycleManifest(skillName, main, staging, baby,
                    old.pinned(), old.disabled(), old.sourceAtomIds());
        });
        audit("promote-" + target.name().toLowerCase(), skillName, versionId, actor, reason);
    }

    public void rejectVersion(String skillName, String versionId, boolean confirmed,
                              String actor, String reason) throws Exception {
        requireConfirmation(confirmed, "reject");
        versions.loadArtifact(skillName, versionId);
        versions.updateManifest(skillName, old -> {
            List<String> baby = new ArrayList<>(old.baby()); baby.remove(versionId);
            String staging = versionId.equals(old.staging()) ? null : old.staging();
            return new SkillLifecycleManifest(skillName, old.main(), staging, baby,
                    old.pinned(), old.disabled(), old.sourceAtomIds());
        });
        audit("reject", skillName, versionId, actor, reason);
    }

    public void rejectCandidate(String candidateId, boolean confirmed, String actor, String reason) throws Exception {
        requireConfirmation(confirmed, "reject candidate");
        SkillCandidate old = candidates.get(candidateId);
        if (old == null) throw new IllegalArgumentException("unknown candidate: " + candidateId);
        candidates.save(new SkillCandidate(old.id(), old.name(), old.description(), CandidateStatus.REJECTED,
                old.cumulativeScore(), old.contributions()));
        audit("reject-candidate", old.name(), candidateId, actor, reason);
    }

    public void pin(String skillName, String versionId, boolean confirmed, String actor) throws Exception {
        requireConfirmation(confirmed, "pin"); versions.loadArtifact(skillName, versionId);
        versions.updateManifest(skillName, old -> new SkillLifecycleManifest(skillName,
                old.main(), old.staging(), old.baby(), versionId, old.disabled(), old.sourceAtomIds()));
        audit("pin", skillName, versionId, actor, "manual pin");
    }

    public void disable(String skillName, boolean disabled, boolean confirmed, String actor) throws Exception {
        requireConfirmation(confirmed, disabled ? "disable" : "enable");
        versions.updateManifest(skillName, old -> new SkillLifecycleManifest(skillName,
                old.main(), old.staging(), old.baby(), old.pinned(), disabled, old.sourceAtomIds()));
        audit(disabled ? "disable" : "enable", skillName, "", actor, "manual state change");
    }

    public void rollback(String skillName, String versionId, boolean confirmed, String actor) throws Exception {
        requireConfirmation(confirmed, "rollback");
        promote(skillName, versionId, Target.MAIN, true, actor, "manual rollback");
        publish("rollback", skillName, versionId);
    }

    public List<SkillDecision> history(String skillName) throws Exception { return versions.decisions(skillName); }
    public com.codepilot.evolution.version.SkillLifecycleManifest manifest(String skillName) throws Exception {
        return versions.manifest(skillName);
    }
    public java.util.List<com.codepilot.evolution.version.SkillEvaluationRecord> evaluations(String skillName) throws Exception {
        return versions.evaluations(skillName);
    }

    private void audit(String action, String skill, String version, String actor, String reason) throws Exception {
        versions.appendDecision(new SkillDecision(clock.millis(), action, skill, version,
                actor == null ? "" : actor, reason == null ? "" : reason));
        publish(action, skill, version);
    }
    private void publish(String action, String skill, String version) {
        if (events != null) events.publish(new com.codepilot.telemetry.EvolutionRuntimeEvent(
                clock.millis(), "", "review", action, skill + ":" + version));
    }
    private static void requireConfirmation(boolean confirmed, String action) {
        if (!confirmed) throw new SecurityException(action + " requires explicit confirmation");
    }
    public record VersionReview(String skillName, String versionId, List<String> sourceAtomIds,
                                List<Long> sourceEventSeqs, List<String> risks,
                                java.util.Map<String,Object> validation, String sourceHash,
                                String synthesizer, String promptVersion, String ruleVersion) { }
}
