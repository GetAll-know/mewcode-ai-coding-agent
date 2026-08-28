package benchmark.slug;

import java.util.Locale;

public final class SlugifierHiddenTest {

    public static void main(String[] args) {
        expect("hello-world", Slugifier.slugify("  Héllo,  WORLD! "));
        expect("creme-brulee", Slugifier.slugify("Crème brûlée"));
        expect("java-agent", Slugifier.slugify("Java___Agent"));
        expect("already-slug", Slugifier.slugify("already--slug"));
        expect("", Slugifier.slugify("---___..."));
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            expect("istanbul", Slugifier.slugify("ISTANBUL"));
        } finally {
            Locale.setDefault(previous);
        }
        try {
            Slugifier.slugify(null);
            throw new AssertionError("null must throw IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
        }
        System.out.println("PASS");
    }

    private static void expect(String expected, String actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("expected=" + expected + ", actual=" + actual);
        }
    }
}
