package com.codepilot.evolution.job;

import com.codepilot.llm.LlmException;

import java.net.SocketTimeoutException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;

/** Stable retry semantics for failures crossing the external-model boundary. */
public final class DistillationFailureClassifier {
    public enum Category { RETRYABLE, CANCELLED, PERMANENT }

    private DistillationFailureClassifier() { }

    public static Category classify(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof CancellationException || current instanceof InterruptedException)
                return Category.CANCELLED;
            if (current instanceof TimeoutException || current instanceof SocketTimeoutException
                    || current instanceof LlmException.RateLimitException
                    || current instanceof LlmException.NetworkException)
                return Category.RETRYABLE;
            if (current instanceof LlmException.AuthenticationException
                    || current instanceof LlmException.ContextTooLongException
                    || current instanceof SecurityException || current instanceof IllegalArgumentException)
                return Category.PERMANENT;
        }
        return Category.RETRYABLE;
    }
}
