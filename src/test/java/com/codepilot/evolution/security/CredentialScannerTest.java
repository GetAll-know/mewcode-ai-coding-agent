package com.codepilot.evolution.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class CredentialScannerTest {
    @TempDir Path tempDir;
    @Test
    void scansConfigAndEventLogsWithoutReturningSecretValues() throws Exception {
        Files.writeString(tempDir.resolve("config.yml"), "api_key: sk-1234567890abcdef\nnormal: yes");
        Files.writeString(tempDir.resolve("session.events.jsonl"), "{\"password\":\"hunter2-secret\"}");
        var findings = new CredentialScanner().scan(tempDir);
        assertEquals(2, findings.size());
        assertFalse(findings.toString().contains("hunter2"));
        assertFalse(findings.toString().contains("sk-123"));
        assertTrue(findings.stream().allMatch(f -> f.hitCount() > 0 && !f.ruleVersion().isBlank()));
    }
}
