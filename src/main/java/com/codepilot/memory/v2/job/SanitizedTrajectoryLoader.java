package com.codepilot.memory.v2.job;

import com.codepilot.memory.v2.extraction.SanitizedTrajectory;

@FunctionalInterface
public interface SanitizedTrajectoryLoader {
    SanitizedTrajectory load(ExtractionJob job) throws Exception;
}
