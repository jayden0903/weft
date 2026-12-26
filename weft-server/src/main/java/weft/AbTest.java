package weft;

import com.mojang.logging.LogUtils;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import javax.annotation.Nullable;
import org.slf4j.Logger;

/**
 * Compares two sides inside one running server. The tested switches are on for one block of ticks and off for the next;
 * a fixed seed ({@code weft.ab.seed}, to repeat a run with another order) decides which side of a pair comes first. A block covers every position of the 20-tick cycle once.
 * {@code net} is the processor time of all network threads per tick, {@code net_mb} the megabytes they allocate, {@code cpu_help} the processor time of Weft's own threads and {@code cpu_all} that of the whole server.
 * Results go to the log, one line per block; {@code scripts/ab.py} evaluates them.
 *
 * <p>With {@code -Dweft.ab.each=true} there are more sides, in a new order each time: all switches on, all off, and for each of them all on but that one.
 * For each phase the two dearest and the two cheapest ticks of a block do not count then.</p>
 */
public final class AbTest {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final boolean HAND = Boolean.getBoolean("weft.ab.hand"); // a test plugin sets the side
    /** Ticks after each change of sides that do not count. More for a switch that throws away what it has built, like {@code areas}. */
    private static final int SKIPPED = Integer.getInteger("weft.ab.skip", 2);
    private static final int BLOCK = SKIPPED + 20;

    private static final boolean EACH = Boolean.getBoolean("weft.ab.each");
    /** The bits of the tested switches that are on. Written by the main thread between ticks only. */
    static int on = -1;

    private static final SplittableRandom ORDER = new SplittableRandom(Long.getLong("weft.ab.seed", 20261223L));
    private static final long[] SUMS = new long[Timings.PHASES.length];
    /** By phase and tick of the block, see {@link #EACH}. */
    private static final long[][] TICKS = EACH ? new long[Timings.PHASES.length][BLOCK - SKIPPED] : null;
    private static boolean first;
    private static long max;
    private static int tick;
    private static int block;
    /** The sides of a round, see {@link #EACH}. */
    private static int[] sides;
    /** What the network threads had used when the ticks that count began. */
    private static long[] net = {0L, 0L, 0L, 0L};

    private AbTest() {
    }

    /** What {@link #on} has for this switch: each its own bit if they are compared with each other, else all bits. */
    static int bit(@Nullable final String tested, final String name) {
        final int place = EACH && tested != null ? List.of(tested.split(",")).indexOf(name) : -1;
        return place < 0 ? -1 : 1 << place;
    }

    private static void nextSide() {
        final String[] names = System.getProperty("weft.ab").split(",");
        if (sides == null) {
            sides = new int[names.length == 1 ? 2 : names.length + 2];
            sides[0] = -1;
            for (int i = 2; i < sides.length; ++i) {
                sides[i] = ~(1 << i - 2);
            }
        }
        final int at = block % sides.length;
        if (at == 0) {
            for (int i = sides.length - 1; i > 0; --i) {
                final int other = ORDER.nextInt(i + 1);
                final int side = sides[i];
                sides[i] = sides[other];
                sides[other] = side;
            }
        }
        on = sides[at];
    }

    private static String side() {
        return on == -1 ? "all" : on == 0 ? "none" : "without " + System.getProperty("weft.ab").split(",")[Integer.numberOfTrailingZeros(~on)];
    }

    static void startTick() {
        if (tick == SKIPPED && Counts.ON) {
            Counts.clear();
        }
        if (tick == SKIPPED) {
            net = weft.net.NetCost.now();
        }
        if (HAND || tick != 0) {
            return;
        }
        if (block % 16 == 0) {
            weft.net.NetCost.look();
        }
        if (EACH) {
            nextSide();
            return;
        }
        if ((block & 1) == 0) {
            first = ORDER.nextBoolean();
        }
        on = first ^ ((block & 1) == 1) ? -1 : 0;
    }

    static void endTick(final long[] phases) {
        if (HAND) {
            return;
        }
        if (tick >= SKIPPED) {
            for (int i = 0; i < SUMS.length; ++i) {
                SUMS[i] += phases[i];
                if (EACH) {
                    TICKS[i][tick - SKIPPED] = phases[i];
                }
            }
            max = Math.max(max, phases[Timings.Phase.TICK.ordinal()]);
        }
        if (++tick < BLOCK) {
            return;
        }
        final boolean arm = on == -1;
        final StringBuilder out = (EACH ? new StringBuilder("{\"round\":").append(block / sides.length).append(",\"side\":\"").append(side()).append('"')
            : new StringBuilder("{\"pair\":").append(block >> 1).append(",\"on\":").append(arm))
            .append(",\"max\":").append(Timings.ms(max));
        for (int i = 0; EACH && i < TICKS.length; ++i) {
            Arrays.sort(TICKS[i]);
            SUMS[i] = Arrays.stream(TICKS[i], 2, TICKS[i].length - 2).sum() / (TICKS[i].length - 4) * (BLOCK - SKIPPED);
        }
        for (final Timings.Phase phase : Timings.PHASES) {
            out.append(",\"").append(phase.name().toLowerCase(Locale.ROOT)).append("\":").append(Timings.ms(SUMS[phase.ordinal()] / (BLOCK - SKIPPED)));
            SUMS[phase.ordinal()] = 0L;
        }
        final long[] now = weft.net.NetCost.now();
        out.append(",\"net\":").append(Timings.ms((now[0] - net[0]) / (BLOCK - SKIPPED))).append(",\"net_mb\":").append(Timings.ms((now[1] - net[1]) / (BLOCK - SKIPPED)))
            .append(",\"cpu_help\":").append(Timings.ms((now[2] - net[2]) / (BLOCK - SKIPPED))).append(",\"cpu_all\":").append(Timings.ms((now[3] - net[3]) / (BLOCK - SKIPPED)));
        LOGGER.info(EACH ? "[weft-ab-each] {}" : "[weft-ab] {}", out.append('}'));
        if (Counts.ON) {
            final StringBuilder counts = new StringBuilder("{\"pair\":").append(block >> 1).append(",\"on\":").append(arm);
            Counts.write(counts);
            LOGGER.info("[weft-counts] {}", counts.append('}'));
        }
        max = 0L;
        tick = 0;
        ++block;
    }
}
