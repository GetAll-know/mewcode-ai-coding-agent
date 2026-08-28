package com.codepilot.memory.v2.job;

import com.codepilot.memory.v2.extraction.CandidateValidationException;

import java.net.SocketTimeoutException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;

public final class ExtractionFailureClassifier {
    public enum Category { RETRYABLE, CANCELLED, PERMANENT }

    private ExtractionFailureClassifier() { }

    public static Category classify(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof CancellationException || current instanceof InterruptedException) {
                return Category.CANCELLED;
            }
            if (current instanceof CandidateValidationException
                    || current instanceof IllegalArgumentException
                    || current instanceof SecurityException) {
                return Category.PERMANENT;
            }
            if (current instanceof TimeoutException || current instanceof SocketTimeoutException
                    || current instanceof IOExceptionMarker) {
                return Category.RETRYABLE;
            }
        }
        return Category.RETRYABLE;
    }

    /** Optional marker for model-provider adapters without coupling Memory to an LLM SDK. */
    public static class IOExceptionMarker extends Exception {
        public IOExceptionMarker(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
