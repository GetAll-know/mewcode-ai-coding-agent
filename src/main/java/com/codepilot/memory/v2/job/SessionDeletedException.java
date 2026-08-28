package com.codepilot.memory.v2.job;

/** Raised by the commit gate when its under-lock tombstone check finds deletion. */
public final class SessionDeletedException extends Exception {
    public SessionDeletedException() {
        super("session deleted");
    }
}
