package com.codepilot.runtime.spi;

import com.codepilot.skill.SkillForkHost;
import com.codepilot.skill.SkillHost;

import java.util.List;

/** Profile service that owns Skill lookup, version resolution, execution, and outcome recording. */
public interface SkillExecutionService {
    List<SkillView> list();

    ExecutionResult execute(String name, String arguments, String sessionId,
                            SkillHost inlineHost, SkillForkHost forkHost);

    record SkillView(String name, String description, String mode, String version) {
        public SkillView {
            if (name == null || name.isBlank()) throw new IllegalArgumentException("skill name is required");
            description = description == null ? "" : description;
            mode = mode == null ? "inline" : mode;
            version = version == null ? "" : version;
        }
    }

    record ExecutionResult(String name, String mode, String output) {
        public ExecutionResult {
            output = output == null ? "" : output;
        }
        public boolean forked() { return "fork".equals(mode); }
    }
}
