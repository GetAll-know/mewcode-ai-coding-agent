package com.codepilot.tool.runtime;

import java.util.Optional;

/** Monotonic guards can only deny or abstain. */
@FunctionalInterface
public interface ToolGuard {
    Optional<String> denial(ToolExecution execution) throws Exception;
}
