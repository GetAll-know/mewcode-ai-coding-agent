package com.mewcode.tool.runtime;

public interface CancellationToken {
    boolean isCancelled();

    static CancellationToken none() { return () -> false; }
}
