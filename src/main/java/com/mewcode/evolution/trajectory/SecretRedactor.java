package com.mewcode.evolution.trajectory;

public final class SecretRedactor {
    public static final String RULE_VERSION = com.mewcode.security.SensitiveText.RULE_VERSION;

    public RedactionResult redact(String input) {
        var result = com.mewcode.security.SensitiveText.redact(input);
        return new RedactionResult(result.text(), RULE_VERSION, result.hitCount());
    }
}
