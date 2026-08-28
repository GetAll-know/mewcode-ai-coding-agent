package benchmark.cache;

public final class LruCacheHiddenTest {

    public static void main(String[] args) {
        try {
            new LruCache<>(0);
            throw new AssertionError("zero capacity must fail");
        } catch (IllegalArgumentException expected) {
        }

        LruCache<String, Integer> cache = new LruCache<>(2);
        cache.put("a", 1);
        cache.put("b", 2);
        expect(1, cache.get("a"));
        cache.put("c", 3);
        if (cache.containsKey("b")) throw new AssertionError("b should be least recently used");
        if (!cache.containsKey("a") || !cache.containsKey("c")) throw new AssertionError("a and c must remain");

        cache.put("a", 10);
        cache.put("d", 4);
        if (cache.containsKey("c")) throw new AssertionError("c should be evicted after updating a");
        expect(10, cache.get("a"));
        if (cache.size() != 2) throw new AssertionError("size must remain bounded");
        System.out.println("PASS");
    }

    private static void expect(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("expected=" + expected + ", actual=" + actual);
        }
    }
}
