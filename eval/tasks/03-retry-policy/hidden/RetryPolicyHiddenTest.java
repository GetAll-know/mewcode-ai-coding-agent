package benchmark.retry;

public final class RetryPolicyHiddenTest {

    public static void main(String[] args) {
        RetryPolicy policy = new RetryPolicy(250, 10_000);
        expect(250, policy.delayForAttempt(1));
        expect(4_000, policy.delayForAttempt(5));
        expect(10_000, policy.delayForAttempt(63));
        expect(10_000, policy.delayForAttempt(Integer.MAX_VALUE));
        expectIllegal(() -> policy.delayForAttempt(0));
        expectIllegal(() -> new RetryPolicy(0, 100));
        expectIllegal(() -> new RetryPolicy(200, 100));
        System.out.println("PASS");
    }

    private static void expect(long expected, long actual) {
        if (expected != actual) throw new AssertionError("expected=" + expected + ", actual=" + actual);
    }

    private static void expectIllegal(Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
        }
    }
}
