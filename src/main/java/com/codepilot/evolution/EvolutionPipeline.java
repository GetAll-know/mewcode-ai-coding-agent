package com.codepilot.evolution;

import com.codepilot.evolution.atom.AtomStore;
import com.codepilot.evolution.atom.AtomizerProvider;
import com.codepilot.evolution.atom.TrajectoryAtom;
import com.codepilot.evolution.candidate.CandidateClusterer;
import com.codepilot.evolution.candidate.CandidateStore;
import com.codepilot.evolution.candidate.ContributionScorer;
import com.codepilot.evolution.trajectory.SecretRedactor;
import com.codepilot.evolution.trajectory.TrajectorySanitizer;
import com.codepilot.evolution.trajectory.TrajectorySource;
import com.codepilot.skill.provider.SkillDescriptor;

import java.util.ArrayList;
import java.util.List;
import com.codepilot.runtime.plugin.RuntimeEventBus;
import com.codepilot.telemetry.EvolutionRuntimeEvent;

public final class EvolutionPipeline {
    public record Result(List<TrajectoryAtom> atoms,
                         List<CandidateClusterer.Result> candidates,
                         String redactionRuleVersion, int redactionHits) { }

    private final SkillEvolutionConfig config;
    private final AtomizerProvider atomizer;
    private final AtomStore atoms;
    private final CandidateStore candidates;
    private final ContributionScorer scorer;
    private final RuntimeEventBus events;

    public EvolutionPipeline(SkillEvolutionConfig config, AtomizerProvider atomizer,
                             AtomStore atoms, CandidateStore candidates,
                             ContributionScorer scorer) {
        this.config = config;
        this.atomizer = atomizer;
        this.atoms = atoms;
        this.candidates = candidates;
        this.scorer = scorer == null ? ContributionScorer.deterministic() : scorer;
        this.events = null;
    }

    public EvolutionPipeline(SkillEvolutionConfig config, AtomizerProvider atomizer,
                             AtomStore atoms, CandidateStore candidates,
                             ContributionScorer scorer, RuntimeEventBus events) {
        this.config = config; this.atomizer = atomizer; this.atoms = atoms;
        this.candidates = candidates;
        this.scorer = scorer == null ? ContributionScorer.deterministic() : scorer;
        this.events = events;
    }

    public Result process(TrajectorySource.Selection source,
                          List<SkillDescriptor> activeSkills) throws Exception {
        if (!config.enabled()) throw new IllegalStateException("skill evolution is disabled");
        publish(source.sessionId(), "pipeline", "started", "");
        try {
            var sanitized = new TrajectorySanitizer().sanitize(source, new SecretRedactor());
            List<TrajectoryAtom> atomized = atomizer.atomize(sanitized.trajectory());
            var routed = new ArrayList<CandidateClusterer.Result>();
            var clusterer = new CandidateClusterer();
            for (TrajectoryAtom atom : atomized) {
                atoms.append(atom);
                routed.add(clusterer.route(atom, scorer.score(atom), activeSkills, candidates, config));
            }
            publish(source.sessionId(), "pipeline", "completed", "atoms=" + atomized.size());
            return new Result(atomized, List.copyOf(routed), sanitized.ruleVersion(), sanitized.hitCount());
        } catch (Exception failure) {
            publish(source.sessionId(), "pipeline", "failed", failure.getClass().getSimpleName());
            throw failure;
        }
    }
    private void publish(String session, String phase, String status, String detail) {
        if (events != null) events.publish(new EvolutionRuntimeEvent(System.currentTimeMillis(), session, phase, status, detail));
    }
}
