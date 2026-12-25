package weft.area;

import java.util.Arrays;
import net.minecraft.server.MinecraftServer;

/**
 * How much faster a team runs the whole tick of an area than one thread. That depends on how much the turns have to do with each other and on how dear they are, so it is measured: in a trial
 * each place of the 20-tick cycle has one tick with a team and one without, and the median of the 20 quotients counts. A trial is repeated after a while, seldom where a team has not been worth it.
 *
 * <p>One for each area and number of threads. Server thread only. Turns that have to do with each other keep their order in a team, so it does not matter for them when a trial is.</p>
 */
final class TeamGain {

    private static final int CYCLE = 20;
    /** Ticks with this number of threads until the next trial. */
    private static final int AGAIN = Integer.getInteger("weft.team.again", 600);
    private static final int SELDOM = 16 * AGAIN;
    /** The same after the first trial: code was still being compiled in it. It doubles from trial to trial. */
    private static final int SOON = Math.max(CYCLE, AGAIN / 4);
    /** For tests: not measured. */
    private static final double FIXED = Double.parseDouble(System.getProperty("weft.team.gain", "0"));
    /** So much is thought possible before the first trial, and to find out whether one is worth it. */
    private static final double HOPE = 2.0;
    /** The gain of an area whose cost has changed by so much is not known any more. */
    private static final double OTHER = 1.6;

    private final long[] alone = new long[CYCLE];
    private final long[] together = new long[CYCLE];
    private int missing = 2 * CYCLE;
    private boolean trial = FIXED == 0.0;
    /** 0 before the first trial is over. */
    private double gain = FIXED;
    /** What one thread needed in the last trial. */
    private long cost;
    private int left;
    /** The last costs. Only a whole cycle is compared with a trial: its ticks differ by more than {@link #OTHER} among themselves. */
    private final long[] recent = new long[CYCLE];
    private int seen;
    private int pause = SOON;

    /**
     * Another number of threads is new here: until it has a trial of its own, what is known for this one counts. {@link HelperGain} compares the two numbers now, and a trial would be in the way.
     *
     * @return whether anything is known
     */
    boolean isLike(final TeamGain other) {
        if (other == this || other.trial || FIXED != 0.0) {
            return false;
        }
        this.gain = other.gain;
        this.cost = other.cost;
        this.trial = false;
        this.left = SOON;
        return true;
    }

    /** Once per tick, before {@link #expected}. */
    void next(final long costNow) {
        if (this.trial || FIXED != 0.0) {
            return;
        }
        this.recent[this.seen++] = costNow;
        boolean other = false;
        if (this.seen == CYCLE) {
            this.seen = 0;
            final long now = middle(this.recent);
            other = now > this.cost * OTHER || now * OTHER < this.cost;
        }
        if ((--this.left <= 0 || other) && !HelperGain.isTrial()) {
            this.trial = true;
            this.seen = 0;
            this.missing = 2 * CYCLE;
            Arrays.fill(this.alone, 0L);
            Arrays.fill(this.together, 0L);
        }
    }

    /** With this gain it has to be worth it. */
    double expected() {
        return this.trial ? Math.max(HOPE, this.gain) : this.gain;
    }

    /** What one thread would need for what a team has needed. */
    double known() {
        return this.gain == 0.0 ? 1.0 : this.gain;
    }

    boolean isTrial() {
        return this.trial;
    }

    /** All kinds of work together are hardly faster with a team. Some of them can be all the same. */
    boolean isLow() {
        return FIXED == 0.0 && !this.trial && this.gain < 1.1;
    }

    /** In a trial: whether this tick is one for the team. */
    boolean wantsTeam() {
        final int place = MinecraftServer.currentTick % CYCLE;
        return this.together[place] == 0L && (this.alone[place] != 0L || (place & 1) == 0);
    }

    /** @param nanos what the whole tick of the area took */
    void measured(final boolean team, final long nanos) {
        if (!this.trial || HelperGain.isTrial()) {
            return;
        }
        final long[] into = team ? this.together : this.alone;
        final int place = MinecraftServer.currentTick % CYCLE;
        if (into[place] == 0L) {
            into[place] = Math.max(1L, nanos);
            if (--this.missing == 0) {
                this.decide();
            }
        }
    }

    private void decide() {
        final double[] quotients = new double[CYCLE];
        for (int i = 0; i < CYCLE; ++i) {
            quotients[i] = (double)this.alone[i] / this.together[i];
        }
        Arrays.sort(quotients);
        this.gain = (quotients[CYCLE / 2 - 1] + quotients[CYCLE / 2]) / 2.0;
        this.cost = middle(this.alone);
        this.trial = false;
        this.left = this.pause;
        this.pause = Math.min(this.gain < 1.05 ? SELDOM : AGAIN, this.pause * 2);
    }

    private static long middle(final long[] costs) {
        final long[] sorted = costs.clone();
        Arrays.sort(sorted);
        return sorted[CYCLE / 2];
    }

    @Override
    public String toString() {
        return this.gain == 0.0 ? "not known yet" : String.format(java.util.Locale.ROOT, "%.2f", this.gain);
    }
}
