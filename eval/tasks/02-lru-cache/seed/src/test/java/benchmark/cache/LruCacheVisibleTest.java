package benchmark.cache;

public final class LruCacheVisibleTest {

    public static void main(String[] args) {
        LruCache<String, Integer> cache = new LruCache<>(2);
        cache.put("a", 1);
        cache.put("b", 2);
        cache.put("c", 3);
        if (cache.containsKey("a") || !cache.containsKey("b") || !cache.containsKey("c")) {
            throw new AssertionError("oldest entry should be evicted");
        }
    }
}
