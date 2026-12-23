package weft.world;

import net.minecraft.server.level.ServerLevel;

/**
 * Some checks go slowly over all chunks, a few in each tick. An area has a table of its own, and if each table looked at as many chunks as that of a whole level, a level with fifty areas
 * would pay fifty times. So an area does its part of what the level does in a tick, by its number of chunks, and a round takes as long as in an undivided level.
 *
 * <p>Counts ticks and chunks, not time: one thread and eight look at the same chunks. By whoever runs the area.</p>
 */
public final class SlowRound {

    private static int made; // main thread

    /** Not all areas are due in the same tick. */
    private final double start = ++made * 0.6180339887498949 % 1.0;
    private long credit = -1L;

    /**
     * @param perTick for the whole level
     * @param size    chunks of this table
     * @return at how many chunks it looks in this tick
     */
    public int take(final ServerLevel level, final int perTick, final int size) {
        final int all = level.weft$areas.rows();
        if (all <= size) {
            return Math.min(perTick, size);
        }
        if (this.credit < 0L) {
            this.credit = (long)(this.start * all);
        }
        this.credit += (long)perTick * size;
        final int count = (int)(this.credit / all);
        this.credit -= (long)count * all;
        return Math.min(count, size);
    }
}
