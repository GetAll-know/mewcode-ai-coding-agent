package com.codepilot.evolution.activation;

import com.codepilot.evolution.canary.CanaryConfig;
import com.codepilot.evolution.canary.CanaryRoute;
import com.codepilot.evolution.canary.CanaryRouter;
import com.codepilot.evolution.version.SkillLifecycleManifest;

/** Resolves the exact immutable version used by a real Skill invocation. */
public final class SkillActivationResolver {
    private final CanaryRouter router;
    public SkillActivationResolver() { this(new CanaryRouter()); }
    public SkillActivationResolver(CanaryRouter router) { this.router = router == null ? new CanaryRouter() : router; }
    public CanaryRoute resolve(String sessionId, SkillLifecycleManifest manifest,
                               CanaryConfig config, String manualVersionOverride) {
        if (sessionId == null || sessionId.isBlank()) throw new IllegalArgumentException("session id is required");
        return router.route(sessionId, manifest, config == null ? CanaryConfig.defaults() : config, manualVersionOverride);
    }
}
