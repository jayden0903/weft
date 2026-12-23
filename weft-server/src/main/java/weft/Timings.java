package weft;

import com.mojang.logging.LogUtils;
import java.util.Arrays;
import java.util.Locale;
import org.slf4j.Logger;
import weft.area.Here;

/**
 * Time per tick phase, measured on the main thread only. Every {@link #WINDOW} ticks one line of JSON goes to the log. {@link Kind} says what a phase
 * is part of. The {@link Kind#DETAIL} ones are only measured with {@code -Dweft.timings.detail=true}.
 */
public final class Timings {

    /** The kinds {@link #ALONE}, {@link #BESIDE} and {@link #AREA} follow each other and add up to the tick. */
    public enum Kind {
        /** The whole tick. */
        TICK,
        /** Computed from the others. */
        SUM,
        /** The world stands still for it. */
        ALONE,
        /** The main thread's work too, but the areas can run at the same time. Today they do not. */
        BESIDE,
        /** Belongs to the land it happens on: any thread can do it for its area. */
        AREA,
        /** Part of the phase before it that has another kind. */
        NESTED,
        /** The same, and entered so often that the clock costs up to 0.5 ms per tick. */
        DETAIL,
        /** Between two ticks. */
        OUTSIDE
    }

    public enum Phase {
        TICK(Kind.TICK),
        /** What the areas can not take away from the main thread: the tick without the phases of kind {@link Kind#AREA}. */
        MAIN_ALONE(Kind.SUM),
        /** The tick without all phases that have a name. */
        UNNAMED(Kind.SUM),

        /** Until the scheduler: listeners of ServerTickStartEvent. */
        TICK_START(Kind.ALONE),
        /** Tasks of plugins, and those of entities. */
        SCHEDULER(Kind.ALONE),
        /** Clicks on chat, functions, what other threads have left for the main thread, time packets. */
        FUNCTIONS(Kind.ALONE),
        /** Border, weather, sleep, brightness, time of a level. */
        LEVEL_FRONT(Kind.ALONE),
        SCHEDULED_TICKS(Kind.AREA),
        RAIDS(Kind.ALONE),
        /** Tickets, status changes, the chunk loaders of players, unloading. */
        CHUNK_SYSTEM(Kind.BESIDE),
        CHUNK_LIST(Kind.AREA), SPAWN_COUNT(Kind.AREA), CHUNK_LOOP(Kind.AREA), SPAWN(Kind.DETAIL),
        /** Phantoms, patrols, cats, sieges, traders. */
        CUSTOM_SPAWNERS(Kind.ALONE),
        BROADCAST(Kind.AREA), TRACKER(Kind.AREA), BLOCK_EVENTS(Kind.AREA),
        DRAGON_FIGHT(Kind.ALONE),
        ACTIVATION(Kind.AREA), ENTITIES(Kind.AREA),
        /** Goal selectors, brains, and entities that are not alive are parts of ENTITIES. */
        DESPAWN(Kind.DETAIL), GOALS(Kind.DETAIL), BRAINS(Kind.DETAIL), OBJECTS(Kind.DETAIL), PLAYERS(Kind.DETAIL), PUSH(Kind.DETAIL), PATHFINDING(Kind.DETAIL),
        BLOCK_ENTITIES(Kind.AREA),
        /** Chunk tasks between two turns or two chunks. The main thread's own, in the middle of phases that belong to areas. */
        MID_TICK(Kind.NESTED),
        /** The second half of the players and what comes after the levels. The three that follow are its parts. */
        CONNECTIONS(Kind.AREA), CONNECTION_TICK(Kind.NESTED), PLAYER_LIST(Kind.NESTED), SEND_CHUNKS(Kind.NESTED),
        /** Players and chunks that are saved in this tick. */
        SAVING(Kind.BESIDE),
        /** The answer to pings, and tasks that other threads gave to the main thread during the tick. */
        TASKS(Kind.ALONE),
        /** What plugins do in ServerTickEndEvent: subtract it from TICK for the time of the server itself. */
        END_LISTENERS(Kind.ALONE),

        /** The main thread waits for others in a loop. */
        PARALLEL_WAIT(Kind.NESTED),
        /** Weft's own work before the tick, in the time that is left between two ticks. Not part of TICK. */
        PAUSE(Kind.OUTSIDE);

        public final Kind kind;

        Phase(final Kind kind) {
            this.kind = kind;
        }
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    static final Phase[] PHASES = Phase.values();
    private static final boolean DETAIL = Boolean.getBoolean("weft.timings.detail");
    private static final int WINDOW = Integer.getInteger("weft.timings.window", 600);

    private static final long[] CURRENT = new long[PHASES.length];
    private static final long[] TOTALS = new long[PHASES.length];
    private static final long[] TICKS = new long[WINDOW];
    private static int ticks;
    private static long pause; // since the last tick
    private static volatile String last = "{}";

    private Timings() {
    }

    public static long start() {
        return Weft.TIMINGS ? System.nanoTime() : 0L;
    }

    /** For phases entered thousands of times per tick: the clock itself then costs up to 0.5 ms per tick. */
    public static long startDetail() {
        return DETAIL ? System.nanoTime() : 0L;
    }

    public static void endDetail(final Phase phase, final long start) {
        if (DETAIL && !Here.onAreaThread()) {
            CURRENT[phase.ordinal()] += System.nanoTime() - start;
        }
    }

    /** For work between two ticks. */
    public static void endPause(final long start) {
        if (Weft.TIMINGS) {
            pause += System.nanoTime() - start;
        }
    }

    /** Main thread only. */
    public static void end(final Phase phase, final long start) {
        if (Weft.TIMINGS) {
            CURRENT[phase.ordinal()] += System.nanoTime() - start;
        }
    }

    /** Called once at the start of every server tick. */
    public static long startTick() {
        if (!Weft.TIMINGS) {
            return 0L;
        }
        Arrays.fill(CURRENT, 0L);
        CURRENT[Phase.PAUSE.ordinal()] = pause;
        pause = 0L;
        if (Weft.AB) {
            AbTest.startTick();
        }
        if (Weft.SCALE) {
            ScaleTest.startTick();
        }
        return System.nanoTime();
    }

    /** Called once at the end of every server tick. */
    public static void endTick(final long start) {
        if (!Weft.TIMINGS) {
            return;
        }
        final long took = System.nanoTime() - start;
        CURRENT[Phase.TICK.ordinal()] = took;
        weft.save.SaveCount.endTick(took);
        long areas = 0L;
        long named = 0L;
        for (final Phase phase : PHASES) {
            areas += phase.kind == Kind.AREA ? CURRENT[phase.ordinal()] : 0L;
            named += phase.kind == Kind.AREA || phase.kind == Kind.ALONE || phase.kind == Kind.BESIDE ? CURRENT[phase.ordinal()] : 0L;
        }
        CURRENT[Phase.MAIN_ALONE.ordinal()] = took - areas;
        CURRENT[Phase.UNNAMED.ordinal()] = took - named;
        if (Weft.AB) {
            AbTest.endTick(CURRENT);
        }
        if (Weft.SCALE) {
            ScaleTest.endTick(CURRENT);
        }
        for (int i = 0; i < CURRENT.length; ++i) {
            TOTALS[i] += CURRENT[i];
        }
        TICKS[ticks++] = took;
        if (ticks < WINDOW) {
            return;
        }
        final long[] sorted = TICKS.clone();
        Arrays.sort(sorted);
        final StringBuilder out = new StringBuilder("{\"ticks\":").append(ticks);
        for (final Phase phase : PHASES) {
            out.append(",\"").append(phase.name().toLowerCase(Locale.ROOT)).append("\":").append(ms(TOTALS[phase.ordinal()] / ticks));
        }
        out.append(",\"p50\":").append(ms(sorted[ticks / 2])).append(",\"p95\":").append(ms(sorted[(int) (ticks * 0.95)]))
            .append(",\"p99\":").append(ms(sorted[(int) (ticks * 0.99)])).append(",\"max\":").append(ms(sorted[ticks - 1]));
        if (Weft.VERIFY) {
            out.append(",\"verify\":").append(Verify.json());
        }
        last = out.append('}').toString();
        LOGGER.info("[weft-timings] {}", last);
        Arrays.fill(TOTALS, 0L);
        ticks = 0;
    }

    /** The last complete window as JSON. */
    public static String last() {
        return last;
    }

    static String ms(final long nanos) {
        return String.format(Locale.ROOT, "%.4f", nanos / 1_000_000.0);
    }
}
