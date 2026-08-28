package com.codepilot.evolution.canary;

import com.codepilot.evolution.version.SkillLifecycleManifest;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

public final class CanaryRouter {
    public CanaryRoute route(String sessionId, SkillLifecycleManifest manifest,
                             CanaryConfig config, String manualVersionOverride) {
        return route(sessionId, manifest, config.enabled() ? config.probability() : 0,
                manualVersionOverride);
    }

    public CanaryRoute route(String sessionId, SkillLifecycleManifest manifest,
                             double probability, String manualVersionOverride) {
        if (probability < 0 || probability > 1) throw new IllegalArgumentException("probability must be in [0,1]");
        if (manifest.disabled()) return new CanaryRoute(null, CanaryRoute.Lane.DISABLED, "skill disabled");
        if (manualVersionOverride != null && !manualVersionOverride.isBlank())
            return new CanaryRoute(manualVersionOverride, CanaryRoute.Lane.MANUAL, "manual override");
        if (manifest.pinned() != null)
            return new CanaryRoute(manifest.pinned(), CanaryRoute.Lane.PINNED, "manifest pin");
        if (manifest.main() == null)
            return new CanaryRoute(null, CanaryRoute.Lane.UNAVAILABLE, "main version unavailable");
        if (manifest.staging() == null || probability == 0)
            return new CanaryRoute(manifest.main(), CanaryRoute.Lane.MAIN, "no canary assignment");
        if (probability == 1 || bucket(sessionId, manifest.skillName(), manifest.staging()) < probability)
            return new CanaryRoute(manifest.staging(), CanaryRoute.Lane.STAGING, "stable canary assignment");
        return new CanaryRoute(manifest.main(), CanaryRoute.Lane.MAIN, "stable main assignment");
    }

    static double bucket(String sessionId, String skillName, String stagingVersion) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                    (sessionId + "\0" + skillName + "\0" + stagingVersion).getBytes(StandardCharsets.UTF_8));
            long positive = ByteBuffer.wrap(digest).getLong() & Long.MAX_VALUE;
            return positive / (double) Long.MAX_VALUE;
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
}
