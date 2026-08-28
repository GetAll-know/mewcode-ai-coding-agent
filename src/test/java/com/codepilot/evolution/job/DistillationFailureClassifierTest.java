package com.codepilot.evolution.job;

import com.codepilot.llm.LlmException;
import org.junit.jupiter.api.Test;

import java.net.SocketTimeoutException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;

import static com.codepilot.evolution.job.DistillationFailureClassifier.Category.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

class DistillationFailureClassifierTest {
    @Test
    void classifiesTimeoutRateLimitNetworkCancellationAndPolicyFailures() {
        assertEquals(RETRYABLE, DistillationFailureClassifier.classify(new TimeoutException("late")));
        assertEquals(RETRYABLE, DistillationFailureClassifier.classify(new SocketTimeoutException("late")));
        assertEquals(RETRYABLE, DistillationFailureClassifier.classify(
                new LlmException.RateLimitException("limited", "PT1S")));
        assertEquals(RETRYABLE, DistillationFailureClassifier.classify(
                new LlmException.NetworkException("offline", new Exception("connection"))));
        assertEquals(CANCELLED, DistillationFailureClassifier.classify(new CancellationException("cancelled")));
        assertEquals(PERMANENT, DistillationFailureClassifier.classify(
                new LlmException.AuthenticationException("bad credential")));
        assertEquals(PERMANENT, DistillationFailureClassifier.classify(new SecurityException("policy")));
    }

    @Test
    void walksWrappedCausesAndKeepsUnknownFailuresRetryable() {
        assertEquals(CANCELLED, DistillationFailureClassifier.classify(
                new IllegalStateException("wrapper", new CancellationException("cancelled"))));
        assertEquals(RETRYABLE, DistillationFailureClassifier.classify(new IllegalStateException("temporary")));
    }
}
