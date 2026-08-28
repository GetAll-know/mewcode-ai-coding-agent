package com.codepilot.session.event;

/** Immutable session metadata stored in the first session/started event. */
public record SessionHeader(
        int formatVersion,
        String cwd,
        long createdAt,
        String parentSessionId,
        Long seedBoundary,
        boolean lossy,
        String profileId
) {
    public SessionHeader(int formatVersion, String cwd, long createdAt, String parentSessionId,
                         Long seedBoundary, boolean lossy) {
        this(formatVersion, cwd, createdAt, parentSessionId, seedBoundary, lossy, "default");
    }
    public SessionHeader {
        if (formatVersion != SessionEvent.FORMAT_VERSION) {
            throw new IllegalArgumentException("unsupported session format: " + formatVersion);
        }
        if (cwd == null || cwd.isBlank()) throw new IllegalArgumentException("cwd is required");
        if (createdAt <= 0) throw new IllegalArgumentException("createdAt must be positive");
        parentSessionId = parentSessionId == null ? "" : parentSessionId;
        if (seedBoundary != null && seedBoundary < 0) {
            throw new IllegalArgumentException("seedBoundary cannot be negative");
        }
        profileId = profileId == null || profileId.isBlank() ? "default" : profileId;
        if (!profileId.matches("[A-Za-z0-9._-]+"))
            throw new IllegalArgumentException("invalid profileId");
    }
}
