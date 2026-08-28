package com.codepilot.runtime.plugin;

/** Explicit marker for a temporary activation failure that may be retried automatically. */
public final class RetryablePluginException extends Exception {
    public RetryablePluginException(String message) {
        super(message);
    }

    public RetryablePluginException(String message, Throwable cause) {
        super(message, cause);
    }
}
