package benchmark.version;

public final class VersionComparatorVisibleTest {

    public static void main(String[] args) {
        less("1.2.0", "1.10.0");
        equal("1.0", "1.0.0");
        greater("2.0.0", "1.9.9");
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
}
