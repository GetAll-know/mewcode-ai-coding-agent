package com.mewcode.evolution.job;

import com.mewcode.session.event.SessionEvent;
import java.util.List;

@FunctionalInterface
public interface SessionEligibilityPolicy {
    Decision evaluate(String sessionId, List<? extends SessionEvent> events);

    record Decision(boolean eligible, String reason) {
        public Decision { reason = reason == null ? "" : reason; }
        public static Decision accepted() { return new Decision(true, ""); }
        public static Decision skip(String reason) { return new Decision(false, reason); }
    }
}
