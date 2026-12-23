package weft.entity;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * How often an entity of a class came into a chunk of the level that had none of that class before. As long as the number is the
 * same, chunks without such an entity still have none, see {@link Absence}. Counts too much in some cases, never too little.
 *
 * <p>Belongs to the entity lookup of a level, {@link RegionCounts} reports. A counter that only grows, for each class that
 * somebody searched for. Only the main thread counts. Turns that run ahead read, see {@link Absence}.</p>
 */
public final class Arrivals {

    /** The number for one class. */
    static final class Counter {
        long value;
    }

    private final Map<Class<?>, Counter> counters = new ConcurrentHashMap<>();

    Counter of(final Class<?> type) {
        return this.counters.computeIfAbsent(type, unused -> new Counter());
    }

    /** A region without counts of its own. It does not report before somebody has searched there. */
    public void newRegion() {
        for (final Counter counter : this.counters.values()) {
            ++counter.value;
        }
    }
}
