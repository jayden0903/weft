package weft.team;

import java.util.Arrays;
import weft.Weft;

/**
 * Whether a team is worth it for one list of entities, and how many threads. Nobody knows that from the number of cores: other servers can be on the machine, or its cores are half of a real one.
 * So now and then a few passes are run the other way, and the faster way stays.
 */
public final class Worth {

    /** What turns have to cost together, in nanoseconds: the plan, the start of the threads and their cold caches cost a team of two about 150 us. */
    private static final double LEAST_WORK = Integer.getInteger("weft.team.leastWork", 300) * 1e3;
    /** Another thread for so much work. */
    private static final double WORK_FOR_A_THREAD = Integer.getInteger("weft.team.workForAThread", 125) * 1e3;
    /** In a crowded area the threads are awake and somebody else has measured that a team is faster: only the plan is left, and that is made ahead. */
    private static final double LEAST_WORK_OF_A_CROWD = Integer.getInteger("weft.team.leastWorkOfACrowd", 80) * 1e3;
    private static final double WORK_FOR_A_THREAD_OF_A_CROWD = Integer.getInteger("weft.team.workForAThreadOfACrowd", 40) * 1e3;
    /** So many passes are compared with as many of the other kind. */
    private static final int SAMPLES = 5;
    /** The first passes of a team are not counted: it has to read all entities, and its threads sleep. */
    private static final int WARMING = 2;
    /** So many passes from one comparison to the next. */
    private static final int PERIOD = Integer.getInteger("weft.team.compareEvery", 1200);
    /** The same in the beginning, and after another way has won: compiled code, plugins and players are still new then. It doubles as long as the answer stays the same. */
    private static final int SOON = Math.min(PERIOD, 100);
    /** A team has to be faster by so much to begin, and stays until it is slower than one thread. */
    private static final double GAIN = 0.9;

    /** What the turns of a pass cost, all threads together: a mean of the last ones. */
    private double work;
    private boolean on = true;
    /** Passes since the last comparison. From {@link #period} on they are run the other way. */
    private int passes;
    private int period = SOON;
    /** So many have been. */
    private int tried;
    private final long[] usual = new long[SAMPLES];
    private final long[] other = new long[SAMPLES];

    /**
     * How many threads run the next pass.
     *
     * @param decided somebody else has measured that a team is worth it for the whole area, see {@code TeamGain}
     */
    int threads(final int most, final boolean decided) {
        if (this.work < (decided ? LEAST_WORK_OF_A_CROWD : LEAST_WORK)) {
            return 1;
        }
        return !decided && this.isTrying() == this.on ? 1 : Math.min(most, 1 + (int)Math.min(1e3, this.work / (decided ? WORK_FOR_A_THREAD_OF_A_CROWD : WORK_FOR_A_THREAD)));
    }

    private boolean isTrying() {
        return PERIOD > 0 && this.passes >= this.period;
    }

    /** The same for a loop that is only compared as a whole, whatever its turns cost. */
    public boolean wantsTeam() {
        this.work = Math.max(this.work, LEAST_WORK);
        return this.isTrying() != this.on;
    }

    /** A pass is over whose turns took so long, all threads together. */
    void took(final double work) {
        this.work = this.work == 0.0 ? work : this.work + (work - this.work) * (1.0 / 16.0);
    }

    /**
     * The same if nobody else decides.
     *
     * @param nanos the time on the clock
     * @param most so many threads there are
     */
    public void compare(final long nanos, final boolean byTeam, final int most) {
        if (this.work < LEAST_WORK || most == 1 || Weft.SCALE || PERIOD <= 0) {
            this.passes = this.tried = 0;
            return;
        }
        if (byTeam == this.on) {
            this.passes = Math.min(this.period, this.passes + 1);
            this.usual[this.passes % SAMPLES] = nanos;
            return;
        }
        if (!this.isTrying()) {
            return; // there were too few entities for a team
        }
        final int sample = this.tried++ - (byTeam ? WARMING : 0);
        if (sample >= 0) {
            this.other[sample] = nanos;
        }
        if (sample == SAMPLES - 1) {
            final long usual = median(this.usual);
            final long other = median(this.other);
            final boolean before = this.on;
            this.on = before ? usual < other : other < usual * GAIN;
            this.period = this.on == before ? Math.min(PERIOD, this.period * 2) : SOON;
            this.passes = this.tried = 0;
        }
    }

    private static long median(final long[] nanos) {
        Arrays.sort(nanos);
        return nanos[SAMPLES / 2];
    }

    @Override
    public String toString() {
        return (this.on ? "a team is faster" : "one thread is faster") + ", turns cost " + Math.round(this.work / 1e3) + " us";
    }
}
