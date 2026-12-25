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
        /** Of it: the code of the plugins themselves. */
        PLUGIN_TASKS(Kind.NESTED),
        /** Clicks on chat, functions, what other threads have left for the main thread, time packets. */
        FUNCTIONS(Kind.ALONE),
        /** Border, weather, sleep, brightness, time of a level. */
        LEVEL_FRONT(Kind.ALONE),
        SCHEDULED_TICKS(Kind.AREA),
        RAIDS(Kind.ALONE),
        /** Tickets, status changes, the chunk loaders of players, unloading. */
        CHUNK_SYSTEM(Kind.BESIDE),
        /** Its parts: tickets that run out, chunks that change their status, chunks that nobody needs. */
        CHUNK_TICKETS(Kind.NESTED), CHUNK_STATUS(Kind.NESTED), CHUNK_UNLOAD(Kind.NESTED),
        /** Chunks that the main thread unloads while the areas run. */
        CHUNK_BESIDE(Kind.NESTED),
        /** Which chunks the players see, in their areas. Part of {@link #CHUNK_SYSTEM} for a level that is one area. */
        CHUNK_LOADER(Kind.AREA),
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
        /** Packets that came for the players of an area while it ran. */
        AREA_PACKETS(Kind.AREA),
        /** Players and chunks that are saved in this tick. */
        SAVING(Kind.BESIDE),
        /** The answer to pings, and tasks that other threads gave to the main thread during the tick. */
        TASKS(Kind.ALONE),
        /** Of it: packets of players. */
        PACKETS(Kind.NESTED),
        /** Which land belongs together, seeds, ids and budgets of the areas; and what is left when they are done. */
        AREA_FRONT(Kind.ALONE), AREA_END(Kind.ALONE),
        /** The tables of the levels get ready for many threads, and for one again. */
        AREA_SHARE(Kind.ALONE),
        /** All areas of all levels: from the moment when the others may begin to the barrier. What the main thread itself does in them is in the phases above as well. */
        AREAS(Kind.AREA),
        /** The sum of the ticks of all areas on all threads, and the longest one. */
        AREA_WORK(Kind.NESTED), AREA_LONGEST(Kind.NESTED),
        /** The part of {@link #AREAS} in which all threads together ran one crowded area after the other. */
        CROWDED(Kind.NESTED),
        /** What plugins do in ServerTickEndEvent: subtract it from TICK for the time of the server itself. */
        END_LISTENERS(Kind.ALONE),

        /** The main thread waits for others in a loop. */
        PARALLEL_WAIT(Kind.NESTED),
        /** Weft's own work before the tick, in the time that is left between two ticks. Not part of TICK. */
        PAUSE(Kind.OUTSIDE),
        /** Packets of players that the server thread has handled between two ticks. */
        PAUSE_PACKETS(Kind.OUTSIDE),
        /** Processor time of all network threads together since the last tick, whatever they did. */
        NET(Kind.OUTSIDE),
        /** Only for looking at what the server thread does alone. */
        X_START_EVENT(Kind.NESTED), X_RATE(Kind.NESTED), X_NEWS(Kind.NESTED), X_HEARTBEAT(Kind.NESTED), X_GLOBAL_REGION(Kind.NESTED), X_FUNCTIONS(Kind.NESTED), X_TAPE_END(Kind.NESTED), X_NEWS_AFTER(Kind.NESTED), X_SAVE_PLAYERS(Kind.NESTED), X_PACKETS_END(Kind.NESTED), X_HELPER_GAIN(Kind.NESTED), X_LEVEL(Kind.NESTED), X_SHARED_BEGIN(Kind.NESTED), X_HAND_OVER(Kind.NESTED), X_CROWDED(Kind.NESTED), X_LEVEL_END(Kind.NESTED), X_TIME(Kind.NESTED), X_TAKE_CONNECTIONS(Kind.NESTED), X_KEEP(Kind.NESTED), X_SOON(Kind.NESTED), X_SENDS_OVER(Kind.NESTED), X_TRACKER_BEGIN(Kind.NESTED), X_LEDGER(Kind.NESTED), X_TABLE_BEGIN(Kind.NESTED), X_SPAWN_LISTENERS(Kind.NESTED), X_SPAWN_START(Kind.NESTED), X_TABLE_END(Kind.NESTED), X_DRAW(Kind.NESTED), X_F_LISTS(Kind.NESTED), X_F_CACHES(Kind.NESTED), X_F_STRIPS(Kind.NESTED), X_F_END(Kind.NESTED), X_PLAYERS_LIST(Kind.NESTED), X_BLOCKS_HELP(Kind.NESTED), X_TRACKER_JOIN(Kind.NESTED), X_BLOCKS_END(Kind.NESTED), X_TRACKER_STRIPS(Kind.NESTED), X_L_TAKES(Kind.NESTED), X_L_WAITS(Kind.NESTED), X_L_LEAVES(Kind.NESTED), X_L_TELLS(Kind.NESTED), X_L_ALONG(Kind.NESTED), X_L_DECIDE(Kind.NESTED), X_L_LONGEST(Kind.NESTED), X_L_HELPED(Kind.NESTED);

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
    /** While areas of divided levels run: they are inside of {@link Phase#AREAS}. */
    private static final long[] INSIDE = new long[PHASES.length];
    private static long areasSince;
    private static final long[] TOTALS = new long[PHASES.length];
    /** The phases of kind {@link Kind#AREA} that ran outside of the areas although levels are divided: what they add to {@link Phase#MAIN_ALONE}. */
    private static final long[] LEFT = new long[PHASES.length];
    private static final long[] TICKS = new long[WINDOW];
    private static int ticks;
    private static long pause; // since the last tick
    private static long pausePackets;
    private static boolean inTick;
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

    /** A packet of a player, main thread. */
    public static void endPacket(final long start) {
        if (Weft.TIMINGS && !Here.onAreaThread() && !weft.area.AreaRun.isBeside()) {
            final long took = System.nanoTime() - start;
            if (inTick) {
                CURRENT[Phase.PACKETS.ordinal()] += took;
            } else {
                pausePackets += took;
            }
        }
    }

    /** The packets of all players at once, main thread. */
    public static void packetRound(final long start) {
        endPacket(start);
    }

    /** Main thread only. */
    public static void end(final Phase phase, final long start) {
        if (Weft.TIMINGS && !Here.onAreaThread()) {
            final long now = System.nanoTime();
            (areasSince != 0L ? INSIDE : CURRENT)[phase.ordinal()] += now - start;
            Picture.phase(phase, start, now);
        }
    }

    /** Main thread: from now on areas of divided levels run. */
    public static void startAreas() {
        areasSince = start();
    }

    /** Main thread: all are done. */
    public static void endAreas(final long work, final long longest) {
        if (Weft.TIMINGS) {
            final long now = System.nanoTime();
            CURRENT[Phase.AREAS.ordinal()] += now - areasSince;
            Picture.phase(Phase.AREAS, areasSince, now);
            CURRENT[Phase.AREA_WORK.ordinal()] += work;
            CURRENT[Phase.AREA_LONGEST.ordinal()] += longest;
            areasSince = 0L;
        }
    }

    /** Main thread: a crowded area is done. {@code more} is what all threads of its team did beyond the time on the clock; less than 0 if they were idle most of the time. */
    public static void endCrowded(final long start, final long more) {
        if (Weft.TIMINGS) {
            final long took = System.nanoTime() - start;
            CURRENT[Phase.CROWDED.ordinal()] += took;
            Picture.phase(Phase.CROWDED, start, start + took);
            endAreas(took + more, 0L);
        }
    }

    /** Called once at the start of every server tick. */
    public static long startTick() {
        if (!Weft.TIMINGS) {
            return 0L;
        }
        Arrays.fill(CURRENT, 0L);
        Arrays.fill(INSIDE, 0L);
        areasSince = 0L;
        CURRENT[Phase.PAUSE.ordinal()] = pause;
        CURRENT[Phase.PAUSE_PACKETS.ordinal()] = pausePackets;
        pause = pausePackets = 0L;
        inTick = true;
        if (Weft.AB) {
            AbTest.startTick();
        }
        if (Weft.SCALE) {
            ScaleTest.startTick();
        }
        if (Picture.ON) {
            Picture.startTick();
        }
        if (weft.area.Trace.ON) {
            weft.area.Trace.startTick();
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
        inTick = false;
        if (weft.area.Trace.ON) {
            weft.area.Trace.endTick(took);
        }
        if (weft.lane.LaneTrace.ON) weft.lane.LaneTrace.endTick();
        weft.save.SaveCount.endTick(took);
        if (Picture.ON) {
            Picture.endTick(start, start + took);
        }
        long areas = 0L;
        long named = 0L;
        for (final Phase phase : PHASES) {
            // if levels are divided, the main thread is alone with all that is not inside
            areas += phase.kind == Kind.AREA && (phase == Phase.AREAS || CURRENT[Phase.AREAS.ordinal()] == 0L) ? CURRENT[phase.ordinal()] : 0L;
            named += phase.kind == Kind.AREA || phase.kind == Kind.ALONE || phase.kind == Kind.BESIDE ? CURRENT[phase.ordinal()] : 0L;
        }
        CURRENT[Phase.MAIN_ALONE.ordinal()] = took - areas;
        CURRENT[Phase.UNNAMED.ordinal()] = took - named;
        for (final Phase phase : PHASES) {
            if (phase.kind == Kind.AREA && phase != Phase.AREAS && CURRENT[Phase.AREAS.ordinal()] != 0L) {
                LEFT[phase.ordinal()] += CURRENT[phase.ordinal()];
            }
        }
        for (int i = 0; i < CURRENT.length; ++i) {
            CURRENT[i] += INSIDE[i];
        }
        CURRENT[Phase.NET.ordinal()] = weft.net.NetLoops.cpuSinceLast();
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
        final StringBuilder out = new StringBuilder("{\"ticks\":").append(ticks).append(",\"at\":").append(net.minecraft.server.MinecraftServer.currentTick);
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
        final StringBuilder left = new StringBuilder();
        for (final Phase phase : PHASES) {
            if (LEFT[phase.ordinal()] / ticks > 500L) {
                left.append(' ').append(phase.name().toLowerCase(Locale.ROOT)).append(' ').append(ms(LEFT[phase.ordinal()] / ticks));
            }
        }
        if (!left.isEmpty()) {
            LOGGER.info("[weft-left] phases of areas outside of them:{}", left);
        }
        Arrays.fill(LEFT, 0L);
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
