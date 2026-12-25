package weft.area;

import java.util.Arrays;

/**
 * Compares two ways to run whole ticks: four blocks, the first and the last in the usual way, the two between in the other. So what gets dearer or cheaper meanwhile is in both. A block has one tick for each
 * place of the 20-tick cycle, after {@link #WARM} that are not counted: threads have slept, and their caches are cold. The median of the 20 quotients counts, so a few dear ticks do not decide. What is
 * clear after two blocks ends there.
 */
final class BlockTrial {

    static final int CYCLE = 20;
    /** Not counted at the beginning of a block. */
    static final int WARM = 2;
    static final int BLOCK = CYCLE + WARM;
    /** Nanoseconds. A longer tick comes near to what players notice. */
    private static final long LONG = 25_000_000L;
    /** Nanoseconds that the long ticks of a trial may take more, all together. */
    private static final long COST = 60_000_000L;
    static final int TICKS = 4 * BLOCK;
    /** So many times as slow after two blocks, and fewer threads will not win any more. */
    private static final double LOST = 1.15;

    private final long[] usual = new long[CYCLE];
    private final long[] other = new long[CYCLE];
    private int ticks = TICKS;
    private int others;
    /** Long ticks in the other way, and the time that they took more. For each block those of the first one are taken away: some servers have a long tick now and then in every way. */
    private int slow;
    private long lost;
    private boolean more;

    /** @param more the other way has more threads. It has to be faster to win, so it has lost if it is not after two blocks */
    void start(final boolean more) {
        this.more = more;
        this.ticks = 0;
        this.others = 0;
        this.slow = 0;
        this.lost = 0L;
        Arrays.fill(this.usual, 0L);
        Arrays.fill(this.other, 0L);
    }

    boolean isRunning() {
        return this.ticks < TICKS;
    }

    /** Whether the next tick runs in the other way. */
    boolean isOther() {
        return isOther(this.ticks / BLOCK);
    }

    static boolean isOther(final int block) {
        return block == 1 || block == 2;
    }

    /** The place of the next tick. */
    int block() {
        return this.ticks / BLOCK;
    }

    int inBlock() {
        return this.ticks % BLOCK;
    }

    /** @return whether the trial is over */
    boolean add(final int place, final long nanos) {
        if (this.ticks % BLOCK >= WARM) {
            (this.isOther() ? this.other : this.usual)[place] += Math.max(1L, nanos);
        }
        if (++this.ticks == 2 * BLOCK) {
            final double faster = this.faster();
            if (faster > HelperChoice.CLEAR || faster * (this.more ? 1.0 : LOST) < 1.0 || this.more && this.votes() <= CYCLE / 2) {
                this.stop();
            }
        }
        return !this.isRunning();
    }

    void stop() {
        this.ticks = TICKS;
    }

    /**
     * After a tick in the other way: whether that is so much slower that there is no need to go on. If a trial falls into the time in which many players join, on a server that needs its threads, each tick
     * without them can take a quarter of a second.
     */
    boolean isTooDear(final long nanos) {
        final long before = this.first();
        if (this.others++ % BLOCK == 0) {
            for (final long usual : this.usual) {
                if (isSlow(usual, before)) {
                    --this.slow;
                    this.lost -= usual - before;
                }
            }
        }
        if (isSlow(nanos, before)) {
            ++this.slow;
            this.lost += nanos - before;
        }
        return this.slow >= 2 && this.lost > (this.isClear() ? COST : 5L * COST); // a single one can be a pause of the garbage collector, and some more a fight
    }

    private static boolean isSlow(final long nanos, final long before) {
        return nanos > LONG && nanos > before + before / 3L;
    }

    /** After a trial that was too dear: whether most ticks were slow, and not only some that would have been slow in any way. */
    boolean isClear() {
        return this.slow * 2 > this.others;
    }

    /** The median tick of the first block, in nanoseconds. Only between it and the last one. */
    private long first() {
        return middle(this.usual);
    }

    /** How many times as fast the ticks were in the other way. */
    double faster() {
        final double[] quotients = new double[CYCLE];
        for (int i = 0; i < CYCLE; ++i) {
            quotients[i] = (double)Math.max(1L, this.usual[i]) / Math.max(1L, this.other[i]);
        }
        Arrays.sort(quotients);
        return (quotients[CYCLE / 2 - 1] + quotients[CYCLE / 2]) / 2.0;
    }

    /** At how many of the {@link #CYCLE} places the way with more threads was the faster one. Where ticks differ much for other reasons, as in a fight, about half of them say so whatever is true. */
    int votes() {
        int votes = 0;
        for (int i = 0; i < CYCLE; ++i) {
            votes += this.more ? this.other[i] < this.usual[i] ? 1 : 0 : this.usual[i] < this.other[i] ? 1 : 0;
        }
        return votes;
    }

    /** So many ticks have run in the other way, or would have if it had gone on to its end. */
    static int others(final int blocks) {
        return blocks * BLOCK;
    }

    /** Nanoseconds that the long ticks of a trial that was given up took more. */
    long lost() {
        return Math.max(0L, this.lost);
    }

    /** The median tick in nanoseconds, after a trial of so many blocks of each way. */
    double middle(final boolean other, final int blocks) {
        return (double)middle(other ? this.other : this.usual) / blocks;
    }

    static long middle(final long[] costs) {
        final long[] sorted = costs.clone();
        Arrays.sort(sorted);
        return sorted[CYCLE / 2];
    }
}
