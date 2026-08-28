package com.codepilot.evolution.synthesis;

import java.util.List;
import java.util.Map;

public record SkillArtifact(String name, String description, String mode,
                            List<String> allowedTools, String skillMarkdown,
                            Map<String, String> references, Map<String, String> scripts,
                            List<FactualStep> factualSteps, List<String> sourceAtomIds,
                            List<Long> sourceEventSeqs, SkillArtifactMetadata metadata) {
    public SkillArtifact(String name, String description, String mode,
                         List<String> allowedTools, String skillMarkdown,
                         Map<String, String> references, Map<String, String> scripts,
                         List<FactualStep> factualSteps, List<String> sourceAtomIds,
                         List<Long> sourceEventSeqs) {
        this(name, description, mode, allowedTools, skillMarkdown, references, scripts,
                factualSteps, sourceAtomIds, sourceEventSeqs, SkillArtifactMetadata.empty());
    }
    public SkillArtifact {
        description = description == null ? "" : description;
        mode = mode == null || mode.isBlank() ? "inline" : mode;
        allowedTools = allowedTools == null ? List.of() : List.copyOf(allowedTools);
        skillMarkdown = skillMarkdown == null ? "" : skillMarkdown;
        references = references == null ? Map.of() : Map.copyOf(references);
        scripts = scripts == null ? Map.of() : Map.copyOf(scripts);
        factualSteps = factualSteps == null ? List.of() : List.copyOf(factualSteps);
        sourceAtomIds = sourceAtomIds == null ? List.of() : List.copyOf(sourceAtomIds);
        sourceEventSeqs = sourceEventSeqs == null ? List.of() : List.copyOf(sourceEventSeqs);
        metadata = metadata == null ? SkillArtifactMetadata.empty() : metadata;
    }
}
