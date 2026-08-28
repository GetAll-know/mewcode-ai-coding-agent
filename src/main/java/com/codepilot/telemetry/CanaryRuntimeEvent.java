package com.codepilot.telemetry;

public record CanaryRuntimeEvent(long time, String skillName, String versionId,
                                 String phase, String status) { }
