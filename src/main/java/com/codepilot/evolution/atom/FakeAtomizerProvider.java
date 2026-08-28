package com.codepilot.evolution.atom;

import com.codepilot.evolution.trajectory.TrajectorySource;

import java.util.List;
import java.util.function.Function;

public final class FakeAtomizerProvider implements AtomizerProvider {
    private final Function<TrajectorySource.Selection, List<TrajectoryAtom>> response;
    public FakeAtomizerProvider(Function<TrajectorySource.Selection, List<TrajectoryAtom>> response) {
        this.response = response;
    }
    public List<TrajectoryAtom> atomize(TrajectorySource.Selection trajectory) {
        List<TrajectoryAtom> atoms = List.copyOf(response.apply(trajectory));
        AtomRanges.validateContinuousCoverage(atoms, trajectory.events().getFirst().seq(),
                trajectory.events().getLast().seq());
        return atoms;
    }
}
