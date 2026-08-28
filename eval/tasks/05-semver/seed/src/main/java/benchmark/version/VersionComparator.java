package benchmark.version;

public final class VersionComparator {

    private VersionComparator() {}

    public static int compare(String left, String right) {
        return left.compareTo(right);
    }
}
