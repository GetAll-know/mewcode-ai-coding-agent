package com.mewcode.evolution.atom;

import com.mewcode.evolution.trajectory.TrajectorySource;

import java.util.List;

public interface AtomizerProvider {
    List<TrajectoryAtom> atomize(TrajectorySource.Selection trajectory) throws Exception;
}
