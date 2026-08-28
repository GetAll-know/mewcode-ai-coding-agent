package benchmark.slug;

public final class SlugifierVisibleTest {

    public static void main(String[] args) {
        expect("hello-world", Slugifier.slugify("Hello World"));
        expect("java-agent", Slugifier.slugify("  Java   Agent  "));
    }

    private static void expect(String expected, String actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("expected=" + expected + ", actual=" + actual);
        }
    }
}
