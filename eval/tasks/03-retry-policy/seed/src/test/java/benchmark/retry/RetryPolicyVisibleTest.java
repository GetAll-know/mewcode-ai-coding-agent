package benchmark.retry;

public final class RetryPolicyVisibleTest {

    public static void main(String[] args) {
        RetryPolicy policy = new RetryPolicy(100, 1_000);
        expect(100, policy.delayForAttempt(1));
        expect(200, policy.delayForAttempt(2));
        expect(800, policy.delayForAttempt(4));
        expect(1_000, policy.delayForAttempt(5));
    }

    private static void expect(long expected, long actual) {
        if (expected != actual) throw new AssertionError("expected=" + expected + ", actual=" + actual);
    }
}
