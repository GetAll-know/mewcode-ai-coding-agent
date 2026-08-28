package com.codepilot.evolution.canary;

public record CanaryRoute(String versionId, Lane lane, String reason) {
    public enum Lane { MAIN, STAGING, PINNED, MANUAL, DISABLED, UNAVAILABLE }
}
