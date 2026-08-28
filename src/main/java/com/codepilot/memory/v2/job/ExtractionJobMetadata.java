package com.codepilot.memory.v2.job;

/** Version identifiers required to reproduce and audit an extraction attempt. */
public record ExtractionJobMetadata(
        String policyVersion,
        String promptVersion,
        String schemaVersion,
        String extractorVersion,
        String modelId,
        String redactionRuleVersion) {
    public ExtractionJobMetadata {
        policyVersion = required(policyVersion, "policyVersion");
        promptVersion = required(promptVersion, "promptVersion");
        schemaVersion = required(schemaVersion, "schemaVersion");
        extractorVersion = required(extractorVersion, "extractorVersion");
        modelId = modelId == null ? "" : modelId;
        redactionRuleVersion = required(redactionRuleVersion, "redactionRuleVersion");
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }
}
