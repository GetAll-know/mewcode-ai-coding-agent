package com.codepilot.security;

import java.util.List;
import java.util.regex.Pattern;

/** Shared low-sensitive text boundary for logs, diagnostics and user-visible errors. */
public final class SensitiveText {
    public static final String RULE_VERSION = "v1";
    private static final int MAX_ERROR_CHARS = 512;
    private static final List<Pattern> RULES = List.of(
            Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----"),
            Pattern.compile("\\b(?:sk|pk)-[A-Za-z0-9_-]{16,}\\b"),
            Pattern.compile("(?i)[\"']?\\b(api[_-]?key|access[_-]?token|token|password|secret)\\b[\"']?"
                    + "\\s*[:=]\\s*[\"']?[^\\s,;}\"']+[\"']?"),
            Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]{12,}"),
            Pattern.compile("\\$\\{[A-Za-z_][A-Za-z0-9_]*(?:_KEY|_TOKEN|_SECRET|_PASSWORD)\\}"),
            Pattern.compile("(?i)\\b(?:jdbc:[^\\s]+|(?:postgres(?:ql)?|mysql|mongodb(?:\\+srv)?|redis)://[^\\s]+)"),
            Pattern.compile("(?i)\\b[A-Z]:\\\\Users\\\\[^\\\\\s]+(?:\\\\[^\\s,;]+)*"),
            Pattern.compile("(?i)(?<![A-Za-z0-9_])/(?:home|Users)/[^/\\s]+(?:/[^\\s,;]+)*"),
            Pattern.compile("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b"),
            Pattern.compile("(?<!\\d)(?:\\+?86[- ]?)?1[3-9]\\d{9}(?!\\d)")
    );

    private SensitiveText() { }

    public static Result redact(String input) {
        String value = input == null ? "" : input;
        int hits = 0;
        for (Pattern rule : RULES) {
            var matcher = rule.matcher(value);
            var output = new StringBuffer();
            while (matcher.find()) {
                hits++;
                matcher.appendReplacement(output, "[REDACTED]");
            }
            matcher.appendTail(output);
            value = output.toString();
        }
        return new Result(value, hits);
    }

    public static String error(Throwable failure) {
        if (failure == null) return "unknown failure";
        String value = failure.getMessage();
        if (value == null || value.isBlank()) value = failure.getClass().getSimpleName();
        return limited(value);
    }

    public static String limited(String value) {
        String redacted = redact(value).text();
        return redacted.length() <= MAX_ERROR_CHARS ? redacted : redacted.substring(0, MAX_ERROR_CHARS);
    }

    public record Result(String text, int hitCount) { }
}
