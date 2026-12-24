package weft.team;

import java.util.Locale;

/**
 * Instructions, cycles and time of the calling thread, for each kind of core that it was on. Only to look into a team on a Mac: {@code -Dweft.team.counts=<library>} names the
 * library that asks the system. A thread that waits for memory has the same instructions and more cycles, one on a slower core or with a lower clock the same cycles and more time.
 */
final class CoreCounts {

    private static final String LIBRARY = System.getProperty("weft.team.counts");
    static final boolean ON = LIBRARY != null;

    static final int PLAN = 0;
    static final int TURNS = 1;
    static final int IDLE = 2;
    /** The first 8 turns of a thread in a pass, the next 24 and the next 64. {@link #TURNS} are those behind them. */
    private static final int WARMING = 3;
    static final int PHASES = 6;
    private static final String[] NAMES = {"plan", "turns", "idle", "first", "second", "third"};
    private int turns;
    static final int NUMBERS = 8;
    private static final double NANOS = 125.0 / 3.0; // of a unit of the clock

    static {
        if (ON) {
            System.load(LIBRARY);
        }
    }

    private final long[] last = new long[NUMBERS];
    private final long[] now = new long[NUMBERS];
    final long[] sums = new long[PHASES * NUMBERS];

    /** For each kind of core instructions, cycles, time in the program and time in the system. */
    private static native void read(long[] into);

    void start() {
        this.turns = 0;
        if (ON) {
            read(this.last);
        }
    }

    /** Another turn begins. */
    void turn() {
        if (ON) {
            final int turns = this.turns;
            if (turns == 8 || turns == 32 || turns == 96) {
                this.end(TURNS);
            }
            this.turns = turns + 1;
        }
    }

    /** What the thread has done since the last call was this. */
    void end(final int what) {
        if (ON) {
            final int turns = this.turns;
            final int phase = what != TURNS || turns > 96 ? what : WARMING + (turns <= 8 ? 0 : turns <= 32 ? 1 : 2);
            read(this.now);
            for (int i = 0; i < NUMBERS; ++i) {
                this.sums[phase * NUMBERS + i] += this.now[i] - this.last[i];
                this.last[i] = this.now[i];
            }
        }
    }

    static String describe(final long[] sums, final double passes, final double turns) {
        final StringBuilder line = new StringBuilder();
        for (int phase = 0; phase < PHASES; ++phase) {
            line.append(phase == 0 ? "" : "; ").append(NAMES[phase]);
            for (int level = 0; level < 2; ++level) {
                final int at = phase * NUMBERS + level * NUMBERS / 2;
                final double nanos = (sums[at + 2] + sums[at + 3]) * NANOS;
                line.append(String.format(Locale.ROOT, " %s %.1f us %.0f ins %.0f cyc (IPC %.2f, %.2f GHz)", level == 0 ? "super" : "| perf", nanos / passes / 1e3, sums[at] / turns, sums[at + 1] / turns,
                    sums[at] / Math.max(1.0, sums[at + 1]), sums[at + 1] / Math.max(1.0, nanos)));
            }
        }
        return line.toString();
    }
}
