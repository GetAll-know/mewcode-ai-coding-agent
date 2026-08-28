package com.codepilot.evolution.canary;

public record CanaryDecision(Status status, String skillName, String mainVersion,
                             String stagingVersion, int mainSamples, int stagingSamples,
                             double mainScore, double stagingScore, String reason) {
    public enum Status { WAIT, PAUSED, PROMOTE, REJECT, TIMEOUT, ALREADY_DECIDED }
}
