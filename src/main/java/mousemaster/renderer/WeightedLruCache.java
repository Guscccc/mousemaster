package mousemaster.renderer;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;

/**
 * An access-ordered cache bounded by the estimated native memory of its values.
 * The newest value is retained even when it alone exceeds the budget, so callers
 * can still use and subsequently replace an unusually large render target.
 */
final class WeightedLruCache<K, V> {

    private final long maxWeight;
    private final ToLongFunction<V> weigher;
    private final Consumer<V> disposer;
    private final BiConsumer<K, V> evictionListener;
    private final LinkedHashMap<K, V> values =
            new LinkedHashMap<>(16, 0.75f, true);
    private long weight;

    WeightedLruCache(long maxWeight, ToLongFunction<V> weigher,
                     Consumer<V> disposer, BiConsumer<K, V> evictionListener) {
        if (maxWeight < 0)
            throw new IllegalArgumentException("Cache weight must not be negative");
        this.maxWeight = maxWeight;
        this.weigher = weigher;
        this.disposer = disposer;
        this.evictionListener = evictionListener;
    }

    V get(K key) {
        return values.get(key);
    }

    void put(K key, V value) {
        long valueWeight = checkedWeight(value);
        V previous = values.put(key, value);
        if (previous != null && previous != value) {
            subtractWeight(checkedWeight(previous));
            disposer.accept(previous);
        }
        if (previous != value)
            addWeight(valueWeight);
        trim();
    }

    void clear() {
        for (Map.Entry<K, V> entry : values.entrySet()) {
            disposer.accept(entry.getValue());
            evictionListener.accept(entry.getKey(), entry.getValue());
        }
        values.clear();
        weight = 0;
    }

    int size() {
        return values.size();
    }

    long weight() {
        return weight;
    }

    private void trim() {
        while (weight > maxWeight && values.size() > 1) {
            var iterator = values.entrySet().iterator();
            Map.Entry<K, V> eldest = iterator.next();
            K key = eldest.getKey();
            V value = eldest.getValue();
            iterator.remove();
            subtractWeight(checkedWeight(value));
            disposer.accept(value);
            evictionListener.accept(key, value);
        }
    }

    private long checkedWeight(V value) {
        long valueWeight = weigher.applyAsLong(value);
        if (valueWeight < 0)
            throw new IllegalArgumentException("Cache value weight must not be negative");
        return valueWeight;
    }

    private void addWeight(long valueWeight) {
        weight = valueWeight > Long.MAX_VALUE - weight ?
                Long.MAX_VALUE : weight + valueWeight;
    }

    private void subtractWeight(long valueWeight) {
        weight = Math.max(0, weight - valueWeight);
    }
}
