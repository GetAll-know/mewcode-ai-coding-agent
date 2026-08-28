package benchmark.version;

public final class VersionComparatorHiddenTest {

    public static void main(String[] args) {
        less("1.0.0-alpha", "1.0.0");
        less("1.0.0-alpha", "1.0.0-alpha.1");
        less("1.0.0-alpha.1", "1.0.0-alpha.beta");
        less("1.0.0-beta.2", "1.0.0-beta.11");
        less("1.0.0-1", "1.0.0-alpha");
        equal("1.0.0+build.1", "1.0.0+build.9");
        equal("1.0", "1.0.0");
        greater("2.1.0", "2.0.99");
        expectIllegal(() -> VersionComparator.compare(null, "1.0.0"));
        System.out.println("PASS");
    }

    private static void less(String left, String right) {
        if (VersionComparator.compare(left, right) >= 0) throw new AssertionError(left + " must be lower than " + right);
    }

    private static void equal(String left, String right) {
        if (VersionComparator.compare(left, right) != 0) throw new AssertionError(left + " must equal " + right);
    }

    private static void greater(String left, String right) {
        if (VersionComparator.compare(left, right) <= 0) throw new AssertionError(left + " must be greater than " + right);
    }

    private static void expectIllegal(Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
        }
    }
}
