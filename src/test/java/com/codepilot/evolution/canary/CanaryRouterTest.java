package com.codepilot.evolution.canary;

import com.codepilot.evolution.version.SkillLifecycleManifest;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CanaryRouterTest {
    private final CanaryRouter router = new CanaryRouter();

    @Test
    void assignmentIsStableAndProbabilityBoundariesAreExact() {
        var manifest = manifest("main", "staging", null, false);
        assertEquals(CanaryRoute.Lane.MAIN, router.route("s", manifest, 0, null).lane());
        assertEquals(CanaryRoute.Lane.STAGING, router.route("s", manifest, 1, null).lane());
        var first = router.route("stable-session", manifest, .2, null);
        for (int i = 0; i < 20; i++) assertEquals(first, router.route("stable-session", manifest, .2, null));
        long staging = java.util.stream.IntStream.range(0, 1000)
                .filter(i -> router.route("s-" + i, manifest, .2, null).lane() == CanaryRoute.Lane.STAGING).count();
        assertTrue(staging > 150 && staging < 250, "stable hash should approximate configured share");
    }

    @Test
    void disabledManualPinnedAndMissingStagingOverrideAutomaticRouting() {
        assertEquals(CanaryRoute.Lane.DISABLED, router.route("s", manifest("m", "s", "p", true), .2, "x").lane());
        assertEquals(CanaryRoute.Lane.MANUAL, router.route("s", manifest("m", "s", "p", false), .2, "x").lane());
        assertEquals(CanaryRoute.Lane.PINNED, router.route("s", manifest("m", "s", "p", false), .2, null).lane());
        assertEquals(CanaryRoute.Lane.MAIN, router.route("s", manifest("m", null, null, false), 1, null).lane());
        assertEquals(CanaryRoute.Lane.MAIN,
                router.route("s", manifest("m", "s", null, false), CanaryConfig.defaults(), null).lane());
    }

    private static SkillLifecycleManifest manifest(String main, String staging, String pinned, boolean disabled) {
        return new SkillLifecycleManifest("demo", main, staging, List.of(), pinned, disabled, List.of());
    }
}
