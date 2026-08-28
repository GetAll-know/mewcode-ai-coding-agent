package com.codepilot.runtime.plugin;

public enum DynamicPluginState {
    DISCOVERED,
    WAITING,
    ACTIVATING,
    ACTIVE,
    QUIESCING,
    DEACTIVATING,
    INACTIVE,
    FAILED,
    REMOVED;

    public boolean canTransitionTo(DynamicPluginState next) {
        if (next == null) return false;
        if (this == next) return this != REMOVED;
        return switch (this) {
            case DISCOVERED -> next == WAITING || next == ACTIVATING
                    || next == ACTIVE || next == FAILED || next == REMOVED;
            case WAITING -> next == DISCOVERED || next == ACTIVATING
                    || next == FAILED || next == REMOVED;
            case ACTIVATING -> next == ACTIVE || next == FAILED;
            case ACTIVE -> next == QUIESCING;
            case QUIESCING -> next == DEACTIVATING || next == FAILED;
            case DEACTIVATING -> next == INACTIVE || next == FAILED;
            case INACTIVE -> next == DISCOVERED || next == WAITING
                    || next == ACTIVATING || next == FAILED || next == REMOVED;
            case FAILED -> next == DISCOVERED || next == QUIESCING || next == REMOVED;
            case REMOVED -> false;
        };
    }
}
