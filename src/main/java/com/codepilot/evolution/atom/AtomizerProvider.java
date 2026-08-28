package com.codepilot.evolution.atom;

import com.codepilot.evolution.trajectory.TrajectorySource;

import java.util.List;

public interface AtomizerProvider {
    List<TrajectoryAtom> atomize(TrajectorySource.Selection trajectory) throws Exception;
}
