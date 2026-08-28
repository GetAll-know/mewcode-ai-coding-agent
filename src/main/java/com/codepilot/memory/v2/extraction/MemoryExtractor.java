package com.codepilot.memory.v2.extraction;

/** External extraction boundary. Implementations return the versioned JSON contract only. */
@FunctionalInterface
public interface MemoryExtractor {
    String extract(SanitizedTrajectory trajectory) throws Exception;
}
