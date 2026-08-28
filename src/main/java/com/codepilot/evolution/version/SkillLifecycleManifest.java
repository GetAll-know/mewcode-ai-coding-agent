package com.codepilot.evolution.version;

import java.util.List;

public record SkillLifecycleManifest(String skillName, String main, String staging,
                                     List<String> baby, String pinned, boolean disabled,
                                     List<String> sourceAtomIds) {
    public SkillLifecycleManifest {
        main = blankToNull(main);
        staging = blankToNull(staging);
        pinned = blankToNull(pinned);
        baby = baby == null ? List.of() : List.copyOf(baby);
        sourceAtomIds = sourceAtomIds == null ? List.of() : List.copyOf(sourceAtomIds);
    }

    public static SkillLifecycleManifest empty(String name) {
        return new SkillLifecycleManifest(name, null, null, List.of(), null, false, List.of());
    }

    private static String blankToNull(String value) { return value == null || value.isBlank() ? null : value; }
}
