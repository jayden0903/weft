package weft.area;

import java.util.Arrays;

/**
 * Compares two ways to run whole ticks: four blocks, the first and the last in the usual way, the two between in the other. So what gets dearer or cheaper meanwhile is in both. A block has one tick for each
 * place of the 20-tick cycle, after {@link #WARM} that are not counted: threads have slept, and their caches are cold. The median of the 20 quotients counts, so a few dear ticks do not decide. What is
 * clear after two blocks ends there.
 *
 * <p>In the fine way there are eight short blocks: usual, other, other, usual, and the same again. A fight gets harder and easier within seconds, and the shorter the blocks the more of that is in both ways. With the
 * ticks of servers on which nothing changed the answer is wrong by 0.10 instead of 0.15 with 100 players in a fight, as if there were twice as many trials. A block is too short there for all places of the cycle, so
 * all ticks of a way count together, without the longest and the shortest ones.</p>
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
    private static final int FINE_BLOCKS = 8;
    static final int MOST_BLOCKS = FINE_BLOCKS;
    private static final int FINE_BLOCK = 10 + WARM;
    /** Of the ticks of a way so many of the longest do not count, and as many of the shortest: one in ten. */
    private static final int LEFT_OUT = 10;
    /** So many times as slow after two blocks, and fewer threads will not win any more. */
    private static final double LOST = 1.15;

    private final long[] usual = new long[CYCLE];
    private final long[] other = new long[CYCLE];
    /** Every tick that counts, one after the other. */
    private final long[][] single = new long[2][2 * CYCLE];
    private final int[] counted = new int[2];
    private int blocks = 4;
    private int length = BLOCK;
    private boolean fine;
    private int ticks = TICKS;
    private int others;
    /** Long ticks in the other way, and the time that they took more. For each block those of the first one are taken away: some servers have a long tick now and then in every way. */
    private double slow;
    private double lost;
    private boolean more;

    /** @param more the other way has more threads. It has to be faster to win, so it has lost if it is not after two blocks */
    void start(final boolean more) {
        this.start(more, false);
    }

    /** @param fine in short blocks. Then {@link #votes} says less */
    void start(final boolean more, final boolean fine) {
        this.fine = fine;
        this.blocks = fine ? FINE_BLOCKS : 4;
        this.length = fine ? FINE_BLOCK : BLOCK;
        this.counted[0] = this.counted[1] = 0;
        this.more = more;
        this.ticks = 0;
        this.others = 0;
        this.slow = 0.0;
        this.lost = 0.0;
        Arrays.fill(this.usual, 0L);
        Arrays.fill(this.other, 0L);
    }

    boolean isRunning() {
        return this.ticks < this.blocks * this.length;
    }

    /** Whether it has gone on to its end. Only when it is over, and not given up. */
    boolean isWhole() {
        return this.counted[1] == 2 * CYCLE;
    }

    /** So many blocks at most, and ticks in one of them. */
    int blocks() {
        return this.blocks;
    }

    int length() {
        return this.length;
    }

    /** So many ticks of each way count. */
    int counted() {
        return this.counted[1];
    }

    /** Whether the next tick runs in the other way. */
    boolean isOther() {
        return isOther(this.ticks / this.length);
    }

    static boolean isOther(final int block) {
        return (block & 3) == 1 || (block & 3) == 2;
    }

    /** The place of the next tick. */
    int block() {
        return this.ticks / this.length;
    }

    int inBlock() {
        return this.ticks % this.length;
    }

    /** @return whether the trial is over */
    boolean add(final int place, final long nanos) {
        if (this.ticks % this.length >= WARM) {
            final int way = this.isOther() ? 1 : 0;
            (way == 1 ? this.other : this.usual)[place] += Math.max(1L, nanos);
            this.single[way][this.counted[way]++] = Math.max(1L, nanos);
        }
        if (++this.ticks == this.blocks / 2 * this.length) {
            final double faster = this.faster();
            if (faster > HelperChoice.CLEAR || faster * (this.more ? 1.0 : LOST) < 1.0 || this.more && this.votes() <= CYCLE / 2) {
                this.stop();
            }
        }
        return !this.isRunning();
    }

    void stop() {
        this.ticks = this.blocks * this.length;
    }

    /**
     * After a tick in the other way: whether that is so much slower that there is no need to go on. If a trial falls into the time in which many players join, on a server that needs its threads, each tick
     * without them can take a quarter of a second.
     */
    boolean isTooDear(final long nanos) {
        final long[] first = Arrays.copyOf(this.single[0], this.counted[0]);
        final long before = middle(first);
        if (this.others++ % this.length == 0) {
            final double blocks = (double)first.length / (this.length - WARM);
            for (final long usual : first) {
                if (isSlow(usual, before)) {
                    this.slow -= 1.0 / blocks;
                    this.lost -= (usual - before) / blocks;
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

    /** How many times as fast the ticks were in the other way. */
    double faster() {
        if (this.fine) {
            return Math.exp(mean(this.single[0], this.counted[0]) - mean(this.single[1], this.counted[1]));
        }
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
        if (this.fine) {
            for (int i = 0; i < this.counted[1]; ++i) {
                votes += this.single[this.more ? 1 : 0][i] < this.single[this.more ? 0 : 1][i] ? 1 : 0;
            }
            return votes * CYCLE / Math.max(1, this.counted[1]);
        }
        for (int i = 0; i < CYCLE; ++i) {
            votes += this.more ? this.other[i] < this.usual[i] ? 1 : 0 : this.usual[i] < this.other[i] ? 1 : 0;
        }
        return votes;
    }

    /** The mean of the logarithms, without those that are left out. */
    private static double mean(final long[] costs, final int count) {
        final long[] sorted = Arrays.copyOf(costs, count);
        Arrays.sort(sorted);
        double sum = 0.0;
        for (int i = count / LEFT_OUT; i < count - count / LEFT_OUT; ++i) {
            sum += Math.log(sorted[i]);
        }
        return sum / (count - 2 * (count / LEFT_OUT));
    }

    /** So many ticks have run in the other way. */
    int others() {
        return this.counted[1] / (this.length - WARM) * this.length;
    }

    /** Nanoseconds that the long ticks of a trial that was given up took more. */
    long lost() {
        return Math.max(0L, (long)this.lost);
    }

    /** The median tick in nanoseconds. */
    double middle(final boolean other) {
        if (this.fine) {
            return middle(Arrays.copyOf(this.single[other ? 1 : 0], this.counted[other ? 1 : 0]));
        }
        return (double)middle(other ? this.other : this.usual) / (this.counted[1] / CYCLE);
    }

    static long middle(final long[] costs) {
        final long[] sorted = costs.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }
}
