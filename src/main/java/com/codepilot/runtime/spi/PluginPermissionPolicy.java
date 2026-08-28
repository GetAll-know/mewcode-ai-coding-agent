package com.codepilot.runtime.spi;

import com.codepilot.tool.ToolCategory;

import java.util.EnumSet;
import java.util.Set;

/** Maximum plugin tool permissions: host, user, and project policy are intersected. */
public final class PluginPermissionPolicy {
    private final Set<ToolCategory> effective;

    public PluginPermissionPolicy(Set<ToolCategory> host, Set<ToolCategory> user,
                                  Set<ToolCategory> project) {
        effective = copy(host);
        effective.retainAll(copy(user));
        effective.retainAll(copy(project));
    }

    public boolean allows(ToolCategory category) {
        return effective.contains(category);
    }

    public Set<ToolCategory> effectivePermissions() {
        return Set.copyOf(effective);
    }

    public static PluginPermissionPolicy trustedDefaults() {
        var all = EnumSet.allOf(ToolCategory.class);
        return new PluginPermissionPolicy(all, all, all);
    }

    private static EnumSet<ToolCategory> copy(Set<ToolCategory> values) {
        return values == null || values.isEmpty()
                ? EnumSet.noneOf(ToolCategory.class) : EnumSet.copyOf(values);
    }
}
