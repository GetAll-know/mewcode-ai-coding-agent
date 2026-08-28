package benchmark.cache;

import java.util.LinkedHashMap;
import java.util.Map;

public final class LruCache<K, V> {

    private final int capacity;
    private final LinkedHashMap<K, V> values;

    public LruCache(int capacity) {
        this.capacity = capacity;
        this.values = new LinkedHashMap<>();
    }

    public V get(K key) {
        return values.get(key);
    }

    public void put(K key, V value) {
        values.put(key, value);
        if (values.size() > capacity) {
            K first = values.keySet().iterator().next();
            values.remove(first);
        }
    }

    public boolean containsKey(K key) {
        return values.containsKey(key);
    }

    public int size() {
        return values.size();
    }

    public Map<K, V> snapshot() {
        return Map.copyOf(values);
    }
}
