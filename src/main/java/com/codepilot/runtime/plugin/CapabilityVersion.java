package com.codepilot.runtime.plugin;

import java.util.regex.Pattern;

/** Small deterministic version validator shared by capability declarations. */
final class CapabilityVersion {
    private static final Pattern VERSION = Pattern.compile(
            "\\d+(?:\\.\\d+){0,3}(?:[-+][A-Za-z0-9.-]+)?");

    private CapabilityVersion() { }

    static String require(String value, String field) {
        if (value == null || value.isBlank() || !VERSION.matcher(value).matches()) {
            throw new IllegalArgumentException(field + " must be a numeric version");
        }
        return value;
    }

    static String normalizeConstraint(String value) {
        if (value == null || value.isBlank()) return "";
        String constraint = value.trim();
        String operator = constraint.startsWith(">=") || constraint.startsWith("<=")
                ? constraint.substring(0, 2)
                : constraint.startsWith(">") || constraint.startsWith("<")
                || constraint.startsWith("=") ? constraint.substring(0, 1) : "=";
        String version = operator.equals("=") && !constraint.startsWith("=")
                ? constraint : constraint.substring(operator.length());
        require(version, "capability version constraint");
        return operator + version;
    }

    static boolean matches(String actual, String constraint) {
        require(actual, "actual capability version");
        if (constraint == null || constraint.isBlank()) return true;
        String normalized = normalizeConstraint(constraint);
        String operator = normalized.startsWith(">=") || normalized.startsWith("<=")
                ? normalized.substring(0, 2) : normalized.substring(0, 1);
        String expected = normalized.substring(operator.length());
        int comparison = compare(actual, expected);
        return switch (operator) {
            case "=" -> comparison == 0;
            case ">=" -> comparison >= 0;
            case ">" -> comparison > 0;
            case "<=" -> comparison <= 0;
            case "<" -> comparison < 0;
            default -> throw new IllegalArgumentException("unsupported version operator: " + operator);
        };
    }

    static int compare(String left, String right) {
        String[] a = left.split("[-+]", 2)[0].split("\\.");
        String[] b = right.split("[-+]", 2)[0].split("\\.");
        for (int index = 0; index < Math.max(a.length, b.length); index++) {
            int x = index < a.length ? Integer.parseInt(a[index]) : 0;
            int y = index < b.length ? Integer.parseInt(b[index]) : 0;
            if (x != y) return Integer.compare(x, y);
        }
        return 0;
    }
}
