package com.codepilot.evolution.security;

import com.codepilot.evolution.trajectory.SecretRedactor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Reports secret-pattern locations and counts without returning matched values. */
public final class CredentialScanner {
    private static final Set<String> EXTENSIONS = Set.of(".json", ".jsonl", ".yaml", ".yml", ".properties", ".env");
    public List<Finding> scan(Path root) throws Exception {
        Path normalized = root.toAbsolutePath().normalize();
        if (!Files.exists(normalized)) return List.of();
        var findings = new ArrayList<Finding>();
        try (var paths = Files.walk(normalized)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                String name = file.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                if (EXTENSIONS.stream().noneMatch(name::endsWith)) continue;
                int lineNo = 0;
                for (String line : Files.readAllLines(file)) {
                    lineNo++;
                    var result = new SecretRedactor().redact(line);
                    if (result.hitCount() > 0)
                        findings.add(new Finding(normalized.relativize(file).toString(), lineNo,
                                result.ruleVersion(), result.hitCount()));
                }
            }
        }
        return List.copyOf(findings);
    }
    public record Finding(String relativePath, int line, String ruleVersion, int hitCount) { }
}
