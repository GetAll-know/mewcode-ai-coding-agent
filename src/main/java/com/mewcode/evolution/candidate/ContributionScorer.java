package com.mewcode.evolution.candidate;

import com.mewcode.evolution.atom.TrajectoryAtom;

@FunctionalInterface
public interface ContributionScorer {
    SkillContribution score(TrajectoryAtom atom);

    static ContributionScorer deterministic() {
        return atom -> new SkillContribution(atom.id(), atom.intent(),
                atom.outcome().completed() ? 8 : 5,
                "deterministic outcome-based initial score");
    }
}
