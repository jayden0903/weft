package weft;

import com.mojang.logging.LogUtils;
import java.util.Locale;
import java.util.SplittableRandom;
import org.slf4j.Logger;

/**
 * Compares two sides inside one running server. The tested switches are on for one block of ticks and off for the next;
 * a fixed seed ({@code weft.ab.seed}, to repeat a run with another order) decides which side of a pair comes first. A block covers every position of the 20-tick cycle once.
 * Results go to the log, one line per block; {@code scripts/ab.py} evaluates them.
 */
public final class AbTest {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final boolean HAND = Boolean.getBoolean("weft.ab.hand"); // a test plugin sets the side
    /** Ticks after each change of sides that do not count. More for a switch that throws away what it has built, like {@code areas}. */
    private static final int SKIPPED = Integer.getInteger("weft.ab.skip", 2);
    private static final int BLOCK = SKIPPED + 20;

    /** True while the tested switches are on. Written by the main thread between ticks only. */
    static boolean arm = true;

    private static final SplittableRandom ORDER = new SplittableRandom(Long.getLong("weft.ab.seed", 20261223L));
    private static final long[] SUMS = new long[Timings.PHASES.length];
    private static boolean first;
    private static long max;
    private static int tick;
    private static int block;

    private AbTest() {
    }

    static void startTick() {
        if (HAND || tick != 0) {
            return;
        }
        if ((block & 1) == 0) {
            first = ORDER.nextBoolean();
        }
        arm = first ^ ((block & 1) == 1);
    }

    static void endTick(final long[] phases) {
        if (HAND) {
            return;
        }
        if (tick >= SKIPPED) {
            for (int i = 0; i < SUMS.length; ++i) {
                SUMS[i] += phases[i];
            }
            max = Math.max(max, phases[Timings.Phase.TICK.ordinal()]);
        }
        if (++tick < BLOCK) {
            return;
        }
        final StringBuilder out = new StringBuilder("{\"pair\":").append(block >> 1).append(",\"on\":").append(arm)
            .append(",\"max\":").append(Timings.ms(max));
        for (final Timings.Phase phase : Timings.PHASES) {
            out.append(",\"").append(phase.name().toLowerCase(Locale.ROOT)).append("\":").append(Timings.ms(SUMS[phase.ordinal()] / (BLOCK - SKIPPED)));
            SUMS[phase.ordinal()] = 0L;
        }
        LOGGER.info("[weft-ab] {}", out.append('}'));
        max = 0L;
        tick = 0;
        ++block;
    }
}
