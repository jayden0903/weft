package weft.area;

import java.util.Arrays;

/**
 * Compares two ways to run whole ticks: four blocks, the first and the last in the one way, the two between in the other. So what gets dearer or cheaper meanwhile is in both. A block has one tick for each
 * place of the 20-tick cycle, after {@link #WARM} that are not counted: threads have slept, and their caches are cold. The median of the 20 quotients counts, so a few dear ticks do not decide.
 */
final class BlockTrial {

    static final int CYCLE = 20;
    /** Not counted at the beginning of a block. */
    static final int WARM = 2;
    private static final int BLOCK = CYCLE + WARM;
    static final int TICKS = 4 * BLOCK;

    private final long[] alone = new long[CYCLE];
    private final long[] together = new long[CYCLE];
    private int ticks = TICKS;

    void start() {
        this.ticks = 0;
        Arrays.fill(this.alone, 0L);
        Arrays.fill(this.together, 0L);
    }

    boolean isRunning() {
        return this.ticks < TICKS;
    }

    /** Whether the other threads take part in the next tick. */
    boolean wantsThreads() {
        final int block = this.ticks / BLOCK;
        return block == 0 || block == 3;
    }

    /** @return whether that was the last one */
    boolean add(final int place, final long nanos) {
        if (this.ticks % BLOCK >= WARM) {
            (this.wantsThreads() ? this.together : this.alone)[place] += Math.max(1L, nanos);
        }
        return ++this.ticks == TICKS;
    }

    /** How many times as fast the ticks were with the other threads. */
    double gain() {
        final double[] quotients = new double[CYCLE];
        for (int i = 0; i < CYCLE; ++i) {
            quotients[i] = (double)Math.max(1L, this.alone[i]) / Math.max(1L, this.together[i]);
        }
        Arrays.sort(quotients);
        return (quotients[CYCLE / 2 - 1] + quotients[CYCLE / 2]) / 2.0;
    }

    /** The median tick in nanoseconds. */
    long middle(final boolean withThreads) {
        final long[] sorted = (withThreads ? this.together : this.alone).clone();
        Arrays.sort(sorted);
        return sorted[CYCLE / 2] / 2L;
    }
}
