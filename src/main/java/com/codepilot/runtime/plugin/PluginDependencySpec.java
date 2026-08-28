package com.codepilot.runtime.plugin;

import java.util.regex.Pattern;

/** Parsed dependency string such as core or core@>=1.2.0. */
record PluginDependencySpec(String id, String operator, String requiredVersion) {
    private static final Pattern VERSION = Pattern.compile("\\d+(?:\\.\\d+){0,3}(?:[-+][A-Za-z0-9.-]+)?");

    static PluginDependencySpec parse(String value) throws PluginLoadException {
        int separator = value == null ? -1 : value.lastIndexOf('@');
        if (separator < 1) return new PluginDependencySpec(value, "", "");
        String id = value.substring(0, separator);
        String constraint = value.substring(separator + 1);
        String operator = constraint.startsWith(">=") || constraint.startsWith("<=")
                ? constraint.substring(0, 2)
                : constraint.startsWith(">") || constraint.startsWith("<") || constraint.startsWith("=")
                ? constraint.substring(0, 1) : "=";
        String version = operator.equals("=") && !constraint.startsWith("=")
                ? constraint : constraint.substring(operator.length());
        if (id.isBlank() || !VERSION.matcher(version).matches())
            throw new PluginLoadException("invalid plugin dependency constraint: " + value);
        return new PluginDependencySpec(id, operator, version);
    }

    boolean matches(String actualVersion) throws PluginLoadException {
        if (operator.isEmpty()) return true;
        if (actualVersion == null || !VERSION.matcher(actualVersion).matches())
            throw new PluginLoadException("invalid plugin version '" + actualVersion + "' for '" + id + "'");
        int comparison = compare(actualVersion, requiredVersion);
        return switch (operator) {
            case "=" -> comparison == 0;
            case ">=" -> comparison >= 0;
            case ">" -> comparison > 0;
            case "<=" -> comparison <= 0;
            case "<" -> comparison < 0;
            default -> false;
        };
    }

    String constraint() { return operator.isEmpty() ? "any" : operator + requiredVersion; }

    private static int compare(String left, String right) {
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
