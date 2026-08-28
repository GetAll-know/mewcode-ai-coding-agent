package com.codepilot.agent;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Detects an agent repeatedly requesting the same tool batch while receiving
 * the same outputs. The third no-progress batch is suppressed and returned to
 * the model as a warning; a fourth identical request terminates the loop.
 *
 * <p>This is deliberately narrower than semantic task-completion detection. It
 * only acts on byte-stable, canonically ordered tool calls, which keeps false
 * positives low while catching a common and expensive agent failure mode.</p>
 */
public final class TaskConvergenceGuard {

    public static final int WARN_AT = 3;
    public static final int STOP_AT = 4;

    public enum Action {
        EXECUTE,
        WARN,
        STOP
    }

    public record Decision(Action action, int consecutiveIdenticalBatches, String message) {}

    private String lastCompletedCallFingerprint;
    private String lastCompletedOutcomeFingerprint;
    private String warnedCallFingerprint;
    private int consecutiveIdenticalOutcomes;

    public Decision beforeExecute(List<StreamingExecutor.ToolCallInfo> calls) {
        if (calls == null || calls.isEmpty()) {
            reset();
            return new Decision(Action.EXECUTE, 0, "");
        }

        String fingerprint = fingerprint(calls);
        if (fingerprint.equals(warnedCallFingerprint)) {
            return new Decision(
                    Action.STOP,
                    STOP_AT,
                    "Task convergence guard stopped the agent after %d identical tool batches. "
                            .formatted(STOP_AT)
                            + "No progress was detected; change the arguments or approach before retrying."
            );
        }
        if (fingerprint.equals(lastCompletedCallFingerprint)
                && consecutiveIdenticalOutcomes >= WARN_AT - 1) {
            warnedCallFingerprint = fingerprint;
            return new Decision(
                    Action.WARN,
                    WARN_AT,
                    "No progress detected: this identical tool batch has been requested %d times. "
                            .formatted(WARN_AT)
                            + "Execution was skipped; change the arguments or approach instead of retrying unchanged."
            );
        }
        int attempt = fingerprint.equals(lastCompletedCallFingerprint)
                ? consecutiveIdenticalOutcomes + 1
                : 1;
        return new Decision(Action.EXECUTE, attempt, "");
    }

    public void recordOutcome(List<StreamingExecutor.ToolCallInfo> calls,
                              List<StreamingExecutor.ToolExecResult> results) {
        if (calls == null || calls.isEmpty()) {
            reset();
            return;
        }

        String callFingerprint = fingerprint(calls);
        String outcomeFingerprint = outcomeFingerprint(callFingerprint, results);
        if (outcomeFingerprint.equals(lastCompletedOutcomeFingerprint)) {
            consecutiveIdenticalOutcomes++;
        } else {
            consecutiveIdenticalOutcomes = 1;
        }
        lastCompletedCallFingerprint = callFingerprint;
        lastCompletedOutcomeFingerprint = outcomeFingerprint;
        if (!callFingerprint.equals(warnedCallFingerprint)) {
            warnedCallFingerprint = null;
        }
    }

    public void reset() {
        lastCompletedCallFingerprint = null;
        lastCompletedOutcomeFingerprint = null;
        warnedCallFingerprint = null;
        consecutiveIdenticalOutcomes = 0;
    }

    static String fingerprint(List<StreamingExecutor.ToolCallInfo> calls) {
        StringBuilder out = new StringBuilder();
        for (StreamingExecutor.ToolCallInfo call : calls) {
            appendString(out, call.toolName());
            appendCanonical(out, call.args());
        }
        return out.toString();
    }

    private static String outcomeFingerprint(
            String callFingerprint, List<StreamingExecutor.ToolExecResult> results) {
        StringBuilder out = new StringBuilder(callFingerprint).append("R[");
        if (results != null) {
            for (StreamingExecutor.ToolExecResult result : results) {
                out.append(result.isError() ? 'E' : 'S');
                appendString(out, result.output());
            }
        }
        return out.append(']').toString();
    }

    private static void appendCanonical(StringBuilder out, Object value) {
        if (value == null) {
            out.append("N;");
            return;
        }
        if (value instanceof Map<?, ?> map) {
            out.append("M{");
            List<Map.Entry<?, ?>> entries = new ArrayList<>(map.entrySet());
            entries.sort(Comparator.comparing(entry -> String.valueOf(entry.getKey())));
            for (Map.Entry<?, ?> entry : entries) {
                appendString(out, String.valueOf(entry.getKey()));
                appendCanonical(out, entry.getValue());
            }
            out.append("}");
            return;
        }
        if (value instanceof Iterable<?> iterable) {
            out.append("L[");
            for (Object item : iterable) appendCanonical(out, item);
            out.append("]");
            return;
        }
        if (value.getClass().isArray()) {
            out.append("A[");
            for (int index = 0; index < Array.getLength(value); index++) {
                appendCanonical(out, Array.get(value, index));
            }
            out.append("]");
            return;
        }
        out.append(value.getClass().getName()).append(':');
        appendString(out, String.valueOf(value));
    }

    private static void appendString(StringBuilder out, String value) {
        String normalized = value == null ? "" : value;
        out.append(normalized.length()).append(':').append(normalized).append(';');
    }
}
