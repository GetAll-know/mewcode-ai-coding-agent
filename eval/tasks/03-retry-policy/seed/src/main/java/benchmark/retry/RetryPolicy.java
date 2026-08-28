package benchmark.retry;

public final class RetryPolicy {

    private final long baseDelayMillis;
    private final long maxDelayMillis;

    public RetryPolicy(long baseDelayMillis, long maxDelayMillis) {
        this.baseDelayMillis = baseDelayMillis;
        this.maxDelayMillis = maxDelayMillis;
    }

    public long delayForAttempt(int attempt) {
        long delay = baseDelayMillis * (1L << (attempt - 1));
        return Math.min(delay, maxDelayMillis);
    }
}
