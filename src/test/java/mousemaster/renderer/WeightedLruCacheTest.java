package mousemaster.renderer;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class WeightedLruCacheTest {

    @Test
    void evictsTheLeastRecentlyUsedValuesByWeight() {
        List<Integer> disposed = new ArrayList<>();
        List<String> evicted = new ArrayList<>();
        WeightedLruCache<String, Integer> cache = new WeightedLruCache<>(8,
                Integer::longValue, disposed::add,
                (key, value) -> evicted.add(key));

        cache.put("a", 4);
        cache.put("b", 4);
        assertEquals(4, cache.get("a")); // Make b the least recently used entry.
        cache.put("c", 4);

        assertNull(cache.get("b"));
        assertEquals(4, cache.get("a"));
        assertEquals(4, cache.get("c"));
        assertEquals(List.of(4), disposed);
        assertEquals(List.of("b"), evicted);
        assertEquals(8, cache.weight());
    }

    @Test
    void replacementDisposesTheOldValueWithoutEvictingTheKey() {
        List<Integer> disposed = new ArrayList<>();
        List<String> evicted = new ArrayList<>();
        WeightedLruCache<String, Integer> cache = new WeightedLruCache<>(10,
                Integer::longValue, disposed::add,
                (key, value) -> evicted.add(key));

        cache.put("a", 3);
        cache.put("a", 5);

        assertEquals(5, cache.get("a"));
        assertEquals(5, cache.weight());
        assertEquals(List.of(3), disposed);
        assertEquals(List.of(), evicted);
    }

    @Test
    void retainsOneOversizedValueAndClearDisposesEverything() {
        List<Integer> disposed = new ArrayList<>();
        List<String> evicted = new ArrayList<>();
        WeightedLruCache<String, Integer> cache = new WeightedLruCache<>(8,
                Integer::longValue, disposed::add,
                (key, value) -> evicted.add(key));

        cache.put("large", 12);
        assertEquals(12, cache.get("large"));
        assertEquals(12, cache.weight());

        cache.put("small", 2);
        assertNull(cache.get("large"));
        cache.clear();

        assertEquals(List.of(12, 2), disposed);
        assertEquals(List.of("large", "small"), evicted);
        assertEquals(0, cache.size());
        assertEquals(0, cache.weight());
    }
}
