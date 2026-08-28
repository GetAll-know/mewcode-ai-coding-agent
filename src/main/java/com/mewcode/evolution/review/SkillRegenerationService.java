package com.mewcode.evolution.review;

import com.mewcode.evolution.SkillEvolutionConfig;
import com.mewcode.evolution.atom.AtomStore;
import com.mewcode.evolution.atom.TrajectoryAtom;
import com.mewcode.evolution.candidate.CandidateStatus;
import com.mewcode.evolution.candidate.CandidateStore;
import com.mewcode.evolution.candidate.SkillContribution;
import com.mewcode.evolution.synthesis.SkillArtifact;
import com.mewcode.evolution.synthesis.SkillSynthesisService;
import com.mewcode.evolution.synthesis.SkillSynthesizer;
import com.mewcode.evolution.trajectory.SecretRedactor;
import com.mewcode.evolution.version.SkillDecision;
import com.mewcode.evolution.version.SkillVersion;
import com.mewcode.evolution.version.SkillVersionStore;
import com.mewcode.session.event.SessionEvent;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/** Performs confirmed, reasoned regeneration from persisted and sanitized evidence. */
public final class SkillRegenerationService {
    private final SkillEvolutionConfig config;
    private final CandidateStore candidates;
    private final AtomStore atoms;
    private final SkillVersionStore versions;
    private final SkillSynthesizer synthesizer;
    private final String configFingerprint;
    private final Function<String, List<? extends SessionEvent>> sessionLoader;
    private final Supplier<List<String>> allowedTools;
    private final Clock clock;

    public SkillRegenerationService(SkillEvolutionConfig config, CandidateStore candidates,
                                    AtomStore atoms, SkillVersionStore versions,
                                    SkillSynthesizer synthesizer, String configFingerprint,
                                    Function<String, List<? extends SessionEvent>> sessionLoader,
                                    Supplier<List<String>> allowedTools) {
        this(config, candidates, atoms, versions, synthesizer, configFingerprint,
                sessionLoader, allowedTools, Clock.systemUTC());
    }

    SkillRegenerationService(SkillEvolutionConfig config, CandidateStore candidates,
                             AtomStore atoms, SkillVersionStore versions,
                             SkillSynthesizer synthesizer, String configFingerprint,
                             Function<String, List<? extends SessionEvent>> sessionLoader,
                             Supplier<List<String>> allowedTools, Clock clock) {
        this.config = config;
        this.candidates = candidates;
        this.atoms = atoms;
        this.versions = versions;
        this.synthesizer = synthesizer;
        this.configFingerprint = configFingerprint == null ? "" : configFingerprint;
        this.sessionLoader = sessionLoader;
        this.allowedTools = allowedTools;
        this.clock = clock;
    }

    public SkillVersion regenerate(String candidateId, String reason, boolean confirmed,
                                   String actor) throws Exception {
        if (!confirmed) throw new SecurityException("regenerate requires explicit confirmation");
        if (!config.enabled() || config.optedOut()) throw new IllegalStateException("Skill Evolution is disabled or opted out");
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("regeneration reason is required");
        var candidate = candidates.get(candidateId);
        if (candidate == null) throw new IllegalArgumentException("unknown candidate: " + candidateId);
        if (candidate.status() != CandidateStatus.READY_FOR_REVIEW)
            throw new IllegalStateException("candidate is not ready for review: " + candidate.status());

        Set<String> ids = candidate.contributions().stream().map(SkillContribution::atomId)
                .collect(java.util.stream.Collectors.toSet());
        List<TrajectoryAtom> evidenceAtoms = atoms.list().stream().filter(atom -> ids.contains(atom.id())).toList();
        if (evidenceAtoms.size() != ids.size()) throw new IllegalStateException("candidate evidence is incomplete");
        var evidenceEvents = new ArrayList<SessionEvent>();
        for (String sessionId : evidenceAtoms.stream().map(TrajectoryAtom::sessionId).distinct().toList())
            evidenceEvents.addAll(sessionLoader.apply(sessionId));
        var manifest = versions.manifest(candidate.name());
        SkillArtifact current = manifest.main() == null ? null : versions.loadArtifact(candidate.name(), manifest.main());
        String safeReason = new SecretRedactor().redact(reason).text();
        SkillArtifact artifact = new SkillSynthesisService().synthesize(candidate, evidenceAtoms,
                evidenceEvents, current, allowedTools.get(), synthesizer, configFingerprint, safeReason);
        SkillVersion version = versions.saveBaby(artifact);
        versions.appendDecision(new SkillDecision(clock.millis(), "regenerate", candidate.name(),
                version.id(), actor == null ? "" : actor, safeReason));
        return version;
    }
}
