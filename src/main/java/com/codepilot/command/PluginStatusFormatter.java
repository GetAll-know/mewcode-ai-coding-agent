package com.codepilot.command;

import com.codepilot.runtime.ApplicationRuntime;

import java.util.Comparator;
import java.util.List;

/** Formats the read-only runtime plugin view used by the local /plugins command. */
public final class PluginStatusFormatter {
    private PluginStatusFormatter() { }

    public static String format(List<ApplicationRuntime.PluginView> plugins) {
        var out = new StringBuilder("Runtime plugins:\n");
        if (plugins == null || plugins.isEmpty()) return out.append("  none\n").toString();
        plugins.stream().sorted(Comparator.comparing(ApplicationRuntime.PluginView::id))
                .forEach(value -> append(out, value));
        return out.toString();
    }

    private static void append(StringBuilder out, ApplicationRuntime.PluginView value) {
        out.append("  ").append(value.id())
                .append(value.version().isBlank() ? "" : "@" + value.version())
                .append(" state=").append(value.state())
                .append(value.requires().isEmpty() ? "" : " requires=" + value.requires());
        if (!value.failureReason().isBlank()) {
            out.append(value.source().isBlank() ? " error=" : " reason=")
                    .append(value.failureReason());
        }
        if (!value.source().isBlank()) out.append(" source=").append(value.source());
        if (!value.offers().isEmpty()) out.append(" offers=").append(value.offers());
        if (!value.capabilityRequirements().isEmpty()) {
            out.append(" needs=").append(value.capabilityRequirements());
        }
        if (!value.bindings().isEmpty()) out.append(" bindings=").append(value.bindings());
        if (value.inFlight() > 0) out.append(" inFlight=").append(value.inFlight());
        if (value.automaticRetryAttempts() > 0) {
            out.append(" retries=").append(value.automaticRetryAttempts());
        }
        if (value.nextRetryAtMillis() > 0) {
            out.append(" nextRetryAt=").append(value.nextRetryAtMillis());
        }
        out.append('\n');
    }
}
