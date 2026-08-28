package com.codepilot.memory.v2.outbox;

import java.util.List;

/** Delivered candidates require a separate source-deletion notification to Skill Evolution. */
public record SessionRetraction(
        List<SkillOutboxEntry> retractedBeforeDelivery,
        List<SkillOutboxEntry> deliveredCandidates) {
    public SessionRetraction {
        retractedBeforeDelivery = retractedBeforeDelivery == null ? List.of() : List.copyOf(retractedBeforeDelivery);
        deliveredCandidates = deliveredCandidates == null ? List.of() : List.copyOf(deliveredCandidates);
    }

    public List<SkillOutboxEntry> retracted() {
        return retractedBeforeDelivery;
    }

    public List<SkillOutboxEntry> delivered() {
        return deliveredCandidates;
    }
}
