package com.codepilot.evolution.trajectory;

public final class SecretRedactor {
    public static final String RULE_VERSION = com.codepilot.security.SensitiveText.RULE_VERSION;

    public RedactionResult redact(String input) {
        var result = com.codepilot.security.SensitiveText.redact(input);
        return new RedactionResult(result.text(), RULE_VERSION, result.hitCount());
    }
}
