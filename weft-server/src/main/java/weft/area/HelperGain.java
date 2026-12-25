package weft.area;

import java.util.Arrays;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import weft.Switch;
import weft.Weft;

/**
 * Whether the other threads are good for anything at all. What they cost shows in many places: listeners that find cold caches, packets for a plugin one by one, a server thread that waits for the end of a
 * turn. So it is measured where all of that is in: the whole tick, with the code of plugins and tasks. Blocks of ticks with all threads are compared with blocks in which the server thread is
 * alone, see {@link BlockTrial}. Where the threads lose they sleep until the next trial.
 *
 * <p>{@link TeamGain} asks the same for one area and its team; it only looks at the area, and only if a team could run there. A trial here waits until none of those is under way.</p>
 *
 * <p>The result of a tick does not depend on how many threads there are. Server thread only.</p>
 */
public final class HelperGain {

    private static final Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final Switch SWITCH = Switch.of("areas.gain", true);
    /** Every answer, not only another one. */
    private static final boolean LOG = Boolean.getBoolean("weft.areas.gain.log");

    private static final int CYCLE = BlockTrial.CYCLE;
    /** Ticks until the next trial at most. In the beginning, and after another answer, it is an eighth of the usual time, and doubles as long as the answer stays the same. */
    private static final int AGAIN = Integer.getInteger("weft.areas.gain.again", 1200);
    private static final int SOON = Math.max(CYCLE, AGAIN / 8);
    private static final int SELDOM = 16 * AGAIN;
    /** Nobody knows anything in the first ticks: areas, plans and compiled code are new. */
    private static final int FIRST = 200;
    /** So much faster the threads have to be to be woken again. */
    private static final double GAIN = 1.03;
    /** The load is another one: what was measured does not count any more. */
    private static final double OTHER = 1.6;
    /** Nanoseconds. Below that it does not matter. */
    private static final long LEAST = 1_000_000L;

    /** Off: a trial goes on to its end whatever it costs. */
    private static final Switch SHORT = Switch.of("areas.gain.short", true);

    private static final BlockTrial TRIAL = new BlockTrial();
    private static final long[] recent = new long[CYCLE];
    private static int seen;
    private static int left = FIRST;
    private static int pause = SOON;
    private static double gain;
    /** What a tick has cost in the way that was chosen, when that was chosen. */
    private static long usual;
    private static boolean helps = true;
    /** The threads take part in this tick. */
    private static boolean now = true;
    private static long start;

    private HelperGain() {
    }

    /** The server thread begins a tick. */
    public static void begin() {
        if (Crew.THREADS == 0 || !Areas.ENABLED || !SWITCH.enabled() || Weft.SCALE || Weft.AB || weft.team.Team.ALWAYS) {
            return;
        }
        final boolean wanted;
        if (!SWITCH.on()) {
            wanted = true;
        } else if (TRIAL.isRunning()) {
            wanted = TRIAL.wantsThreads();
        } else {
            wanted = helps;
        }
        if (wanted != now && !Crew.isBusy()) {
            now = wanted;
            Crew.use(wanted ? Crew.THREADS : 0);
        }
        start = System.nanoTime();
    }

    /** All that belongs to the tick is done, also the packets that have come meanwhile. */
    public static void end() {
        if (start == 0L || !SWITCH.on()) {
            return;
        }
        final long nanos = System.nanoTime() - start;
        if (TRIAL.isRunning()) {
            if (!TRIAL.wantsThreads() && SHORT.on() && TRIAL.isTooDear(nanos)) {
                decide(true, (double)nanos / TRIAL.first(), TRIAL.first(), nanos);
                TRIAL.stop();
            } else if (TRIAL.add(MinecraftServer.currentTick % CYCLE, nanos)) {
                decide();
            }
            return;
        }
        recent[seen++ % CYCLE] = nanos;
        boolean other = false;
        if (seen % CYCLE == 0 && usual != 0L) {
            final long middle = middle(recent);
            other = middle > LEAST && (middle > usual * OTHER || middle * OTHER < usual);
        }
        if ((--left <= 0 || other) && (!AreaRun.hasTrial() || left <= -SOON)) { // areas that are always new are always in a trial
            if (middle(recent) < LEAST) {
                left = CYCLE; // not worth asking
                return;
            }
            TRIAL.start();
        }
    }

    /** Whole ticks are being compared: nothing else is tried out now. */
    static boolean isTrial() {
        return TRIAL.isRunning();
    }

    private static void decide() {
        final double measured = TRIAL.gain();
        decide(measured >= (helps ? 1.0 : GAIN), measured, TRIAL.middle(true), TRIAL.middle(false));
    }

    private static void decide(final boolean answer, final double measured, final long together, final long alone) {
        gain = measured;
        final boolean before = helps;
        helps = answer;
        usual = answer ? together : alone;
        seen = 0;
        pause = helps == before ? Math.min(SELDOM, pause * 2) : SOON;
        left = pause;
        if (helps != before || LOG) {
            LOGGER.info("[weft-areas] {}: a tick with them takes {} ms, without {} ms", helps ? "The other threads help" : "The server thread is faster alone, the others sleep",
                String.format(java.util.Locale.ROOT, "%.2f", together / 1.0E6), String.format(java.util.Locale.ROOT, "%.2f", alone / 1.0E6));
        }
    }

    private static long middle(final long[] costs) {
        final long[] sorted = costs.clone();
        Arrays.sort(sorted);
        return sorted[CYCLE / 2];
    }

    static String describe() {
        return gain == 0.0 ? "not known yet" : String.format(java.util.Locale.ROOT, "%.2f times as fast as the server thread alone%s", gain, helps ? "" : ", so they sleep");
    }
}
