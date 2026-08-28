package com.codepilot.evolution.synthesis;

import com.codepilot.evolution.atom.TrajectoryAtom;
import com.codepilot.evolution.candidate.SkillCandidate;
import com.codepilot.session.event.SessionEvent;

import java.util.List;

public record SkillSynthesisContext(SkillCandidate candidate, List<TrajectoryAtom> atoms,
                                    List<? extends SessionEvent> sourceEvents,
                                    SkillArtifact currentVersion,
                                    List<String> currentlyAllowedTools,
                                    String reviewReason) {
    public SkillSynthesisContext(SkillCandidate candidate, List<TrajectoryAtom> atoms,
                                 List<? extends SessionEvent> sourceEvents,
                                 SkillArtifact currentVersion,
                                 List<String> currentlyAllowedTools) {
        this(candidate, atoms, sourceEvents, currentVersion, currentlyAllowedTools, "");
    }
    public SkillSynthesisContext {
        atoms = atoms == null ? List.of() : List.copyOf(atoms);
        sourceEvents = sourceEvents == null ? List.of() : List.copyOf(sourceEvents);
        currentlyAllowedTools = currentlyAllowedTools == null ? List.of() : List.copyOf(currentlyAllowedTools);
        reviewReason = reviewReason == null ? "" : reviewReason;
    }
}
