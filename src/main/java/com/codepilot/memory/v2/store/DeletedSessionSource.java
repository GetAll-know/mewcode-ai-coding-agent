package com.codepilot.memory.v2.store;

import java.util.Set;

/** Supplies durable Session tombstones before a current projection is exposed. */
@FunctionalInterface
public interface DeletedSessionSource {
    Set<String> deletedSessionIds() throws Exception;

    static DeletedSessionSource empty() { return Set::of; }
}
