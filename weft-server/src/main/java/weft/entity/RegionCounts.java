package weft.entity;

import ca.spottedleaf.moonrise.common.list.EntityList;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import java.util.ArrayList;
import javax.annotation.Nullable;
import net.minecraft.world.entity.Entity;
import weft.Switch;
import weft.state.SharedMap;
import weft.area.Cause;
import weft.area.Gate;

/**
 * How many entities of a class one region of the entity lookup (32x32 chunks) holds. Most searches of mobs are for a
 * class that is nowhere near (villagers, iron golems, turtles), these can skip the whole region. A class is counted from
 * the first time somebody searches for it.
 *
 * <p>The counts cover all chunks of the region, also those that are not visible to searches yet. So only zero means
 * something. {@code EntityLookup} reports every change and is the lock: whoever changes a list of entities there holds it until
 * the change is counted, so a class can be counted for the first time beside other areas. Reading needs no lock. What a thread has changed
 * itself is in what it reads, and a bit of another area does not touch the bits of its own.</p>
 *
 * <p>With {@link #CHUNKS} the chunks are told apart, so that a search only looks at those that have such an entity.</p>
 */
public final class RegionCounts {

    public static final Switch SWITCH = Switch.of("classcount", true);

    public static final Switch CHUNKS = Switch.of("classchunks", true);

    private static final int ROW_LENGTH = 32;
    private static final int[] NOWHERE = new int[ROW_LENGTH];

    /** What is known about one class. Alone in its cache lines: the regions of several areas are changed all the time by several threads, and every goal looks at {@link #arrivals}. */
    static final class Count extends weft.state.Padded {
        final Class<?> type;
        /** How often an entity of the class came into a chunk of the region that had none before. As long as it is the same, chunks without one still have none. Sometimes counts too much. */
        long arrivals;
        /** Per chunk, null without {@link #CHUNKS}. */
        final int[] inChunk;
        /** For every row of chunks the bits of those that have an entity of the class, null without {@link #CHUNKS}. */
        final int[] rows;
        int all;

        Count(final Class<?> type, final int chunks) {
            this.type = type;
            this.inChunk = CHUNKS.enabled() ? new int[chunks] : null;
            this.rows = CHUNKS.enabled() ? new int[ROW_LENGTH] : null;
        }

        void changed(final int by, final int chunk) {
            this.all += by;
            if (this.rows == null) {
                return;
            }
            final int count = this.inChunk[chunk] += by;
            final int bit = 1 << chunk; // the lowest 5 bits
            if (count == by && by > 0) {
                ++this.arrivals;
            }
            final int row = chunk / ROW_LENGTH;
            this.rows[row] = count == 0 ? this.rows[row] & ~bit : this.rows[row] | bit;
        }
    }

    private final SharedMap<Class<?>, Count> counts = new SharedMap<>();
    /** The same, for those who change them. */
    private final ArrayList<Count> all = new ArrayList<>();
    private final Object lock;

    /** @param lock what everybody holds who calls {@link #changed} */
    public RegionCounts(final Object lock) {
        this.lock = lock;
    }

    /** @param chunk the index in the region */
    public void changed(final Entity entity, final int by, final int chunk) {
        for (int i = 0, size = this.all.size(); i < size; ++i) {
            final Count count = this.all.get(i);
            if (count.type.isInstance(entity)) {
                count.changed(by, chunk);
            }
        }
    }

    public void changed(final ChunkEntitySlices slices, final int by, final int chunk) {
        final EntityList entities = slices.weft$entities();
        final Entity[] raw = entities.getRawData();
        for (int i = 0, size = entities.size(); i < size; ++i) {
            this.changed(raw[i], by, chunk);
        }
    }

    /** The region goes, so it counts no more arrivals: whoever remembers one of its numbers has to look again. With the lock. */
    public void over() {
        for (int i = 0, size = this.all.size(); i < size; ++i) {
            ++this.all.get(i).arrivals;
        }
    }

    /** @param region the chunks of this region, some are null */
    public boolean hasNone(final Class<?> type, final ChunkEntitySlices[] region) {
        return TickThread.isTickThread() && this.of(type, region).all == 0; // others may be in the middle of a change
    }

    /**
     * The chunks of the region that have entities of the class: 32 rows (z), one bit per chunk (x). Null if not known.
     *
     * @param region the chunks of this region, some are null
     */
    @Nullable
    public int[] chunksWith(final Class<?> type, final ChunkEntitySlices[] region) {
        if (!TickThread.isTickThread()) {
            return null;
        }
        final Count count = this.of(type, region);
        return count.all == 0 ? NOWHERE : CHUNKS.on() ? count.rows : null;
    }

    /** Whether an answer of {@link #chunksWith} has no chunk at all. */
    public static boolean isNowhere(final int[] rows) {
        return rows == NOWHERE;
    }

    Count of(final Class<?> type, final ChunkEntitySlices[] region) {
        final Count known = this.counts.get(type);
        return known != null ? known : this.startCounting(type, region);
    }

    private Count startCounting(final Class<?> type, final ChunkEntitySlices[] region) {
        Gate.outside(Cause.INDEX);
        synchronized (this.lock) {
            final Count known = this.counts.get(type);
            if (known != null) {
                return known; // another turn was faster
            }
            final Count count = new Count(type, region.length);
            for (int chunk = 0; chunk < region.length; ++chunk) {
                if (region[chunk] != null) {
                    final EntityList entities = region[chunk].weft$entities();
                    final Entity[] raw = entities.getRawData();
                    int found = 0;
                    for (int i = 0, size = entities.size(); i < size; ++i) {
                        found += type.isInstance(raw[i]) ? 1 : 0;
                    }
                    if (found != 0) {
                        count.changed(found, chunk);
                    }
                }
            }
            this.all.add(count);
            this.counts.put(type, count);
            return count;
        }
    }
}
