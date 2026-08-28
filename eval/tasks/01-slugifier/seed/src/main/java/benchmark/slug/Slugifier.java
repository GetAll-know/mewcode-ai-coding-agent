package benchmark.slug;

public final class Slugifier {

    private Slugifier() {}

    public static String slugify(String input) {
        return input.trim()
                .toLowerCase()
                .replaceAll("\\s+", "-")
                .replaceAll("[^a-z0-9-]", "");
    }
}
