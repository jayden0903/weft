package weft.area;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.HashCommon;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;
import javax.annotation.Nullable;
import net.minecraft.CrashReport;
import net.minecraft.ReportedException;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;
import weft.Counts;
import weft.Switch;
import weft.Timings;
import weft.kinds.LandAhead;
import weft.lane.HandOver;
import weft.lane.Lane;
import weft.lane.LaneStats;
import weft.lane.PluginTurns;
import weft.net.Tape;
import weft.state.Shared;
import weft.state.TurnState;
import weft.team.PlayerTurns;
import weft.team.Route;
import weft.team.Team;
import weft.turn.Turns;

/**
 * The tick of the levels, cut into what the main thread does for a level and what belongs to an area. There are two ways through it:
 *
 * <p>{@link #tick}, for levels that are divided: the main thread does the <b>front</b> of all levels, then every area of every level has its whole tick in one go, on any thread
 * of the {@link Crew}, the dearest first, and there is one barrier; then comes the <b>end</b>, on the main thread again. In an area everything is in Paper's order.</p>
 *
 * <p>{@link #level}, for a level that is one area: all steps in the order of {@code ServerLevel.tick}, which is Paper's loop and stays next to it for
 * {@code weft.areas=false}: whoever changes the one has to look at the other.</p>
 */
public final class AreaRun {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Entities that came into an area while it ran, or into another level: their turn comes when everybody has had his. Main thread only. */
    private static final List<Entity> ARRIVALS = new ArrayList<>();
    /** Those that have one more turn, in the level that they have come into. */
    private static final List<Entity> AGAIN = new ArrayList<>();
    /** The last one that was put into another level, by its id, where it was, and whether it has had its turn there. */
    private static int leftId;
    @Nullable
    private static ServerLevel left;
    private static boolean hadTurn;
    /** Between the start of the areas of divided levels and the barrier. Written by the main thread while no area runs. */
    private static boolean beside;
    /** Between two ticks, for {@link PacketRound}: whoever comes into another area or level now has his turn in the next tick, as everybody. */
    private static boolean inRound;
    /** See {@link #endsInTurns()}. Written by the main thread before the others begin, and when they are done. */
    private static boolean endsInTurns;
    /** For how many connections that was all, by thread. The numbers of two threads are not in the same cache line. */
    private static final int[] ENDED = new int[(Crew.THREADS + Crew.SPARES + 1) * 32];
    private static final int APART = 32;
    /** The others. */
    private static final List<Connection> NOT_ENDED = new ArrayList<>();
    /** How many connections have ticked with their areas in this tick. Main thread. */
    private static int ticked;
    private static int tickedAt;

    /** So long the threads stay awake for work that will probably come: the areas after the tasks of plugins, the packets after the end of the levels. */
    public static final long AWAKE_NANOS = Long.getLong("weft.areas.awakeMicros", 300L) * 1_000L;

    /** For {@link #sorted}: nobody has more areas, and no tick is longer. */
    private static final int PLACE_BITS = 20;
    private static final Area[] NONE = {};
    private static final long MOST_NANOS = (1L << 63 - PLACE_BITS) - 1L;

    /** Off: the server thread saves chunks and players, one after the other. */
    private static final Switch SAVES = Switch.of("areas.saves", true);
    /** Off: the server thread goes to every connection of a crowded area once more when the turns of its player are over. */
    private static final Switch END = Switch.of("crowd.end", true);
    private static final Switch ORDER = Switch.of("areas.order", true);
    /** Off: the server thread looks for the connections of a crowded area, and at what has changed about its players, itself. See {@link weft.world.LoaderPass}. */
    private static final Switch ALONG = Switch.of("crowd.along", true);
    /** Off: chunks that nobody holds any more are unloaded when the areas are done. */
    private static final Switch UNLOADS = Switch.of("areas.unloads", true);
    /** For measurements: the tables and gates work as with several threads although there is only one, so that {@code -Dweft.ab} shows what that costs. */
    private static final Switch AS_MANY = Switch.of("areas.asmany", false);

    /** One thread runs this area in this tick to find out what a team is good for there, or null. Main thread. */
    @Nullable
    private static Area trial;
    /** Nanoseconds. What is cheaper is done before a team has a plan. */
    private static final long LEAST_CROWDED = 300_000L;

    private AreaRun() {
    }

    // ---- all levels

    /**
     * In this tick, or in the last one until that is known: whether other threads run areas. If not, they sleep while the server thread runs its own, and whoever has a piece for them wakes them: on a
     * machine with few cores a thread that waits awake takes half of the core of the server thread.
     */
    private static boolean shared = true;
    /** Off: they stay awake as long as areas run. */
    private static final Switch SLEEP = Switch.of("areas.sleep", true);

    /** Whether the other threads stay awake until the last area is done. */
    public static boolean isShared() {
        return shared;
    }

    /** One tick of all levels, instead of Paper's loop over them. Main thread. */
    public static void tick(final MinecraftServer server, final BooleanSupplier hasTimeLeft) {
        final boolean several = Crew.given() > 1 || AS_MANY.on() || Team.ALWAYS;
        final List<ServerLevel> levels = new ArrayList<>();
        final List<ServerLevel> whole = new ArrayList<>(0);
        ticked = 0;
        tickedAt = MinecraftServer.currentTick;
        if (weft.Weft.VERIFY && Crew.areAway()) { // from the front of the last tick until here, with everything between the ticks
            weft.Verify.check("kinds.route.quiet", Crew.woken() == wokenBefore && Crew.parallelism() == 1 && !Crew.isHolding(), () -> "somebody was woken although there was nothing to share");
        }
        if (several && shared) {
            Crew.hold();
        }
        try {
            for (final ServerLevel level : server.getAllLevels()) {
                final long x15front = Timings.start();
                guard(level, () -> {
                    if (Fault.ON) Fault.inArea("front");
                    server.weft$beforeLevel(level);
                    front(level);
                });
                Timings.end(Timings.Phase.X_LEVEL, x15front);
                (level.weft$areas.isDivided() ? levels : whole).add(level);
            }
            if (LandAhead.SWITCH.enabled()) {
                LandAhead.close(); // the fronts have done that, but for one that failed before it came to it
            }
            long start = Timings.start();
            final Area[] areas = sorted(levels);
            trial = null;
            FullMachine.next();
            final boolean routed = Crew.given() > 1 && Route.isOn();
            final List<Area> crowded = routed ? takeRouted(areas, levels) : several && !FullMachine.isFull() ? takeCrowded(areas, levels) : List.of();
            final List<Area> others = new ArrayList<>(Arrays.asList(areas));
            others.removeAll(crowded);
            final Area heard = routed ? AreaRun.heard : null;
            AreaRun.heard = null;
            if (heard != null) {
                others.remove(heard);
            }
            // nothing is left to share: the tick is that of a server with one thread
            final boolean quiet = routed && whole.isEmpty() && crowded.isEmpty() && (heard == null ? areas.length < 2 : Route.isLittle(others));
            if (quiet && heard != null) {
                others.addFirst(heard);
            }
            if (quiet != Crew.areAway()) {
                weft.world.TicketTurn.over(); // one of them can still be at those that run out
                Crew.sendAway(quiet);
            }
            final boolean parallel = several && !quiet;
            wokenBefore = quiet && weft.Weft.VERIFY ? Crew.woken() : 0L;
            final List<Area> ofServerThread = Slate.isAnyLoud(levels) ? new ArrayList<>(Allot.takeLoud(others, Crew.parallelism())) : new ArrayList<>(0); // else the areas themselves are not looked at
            if (heard != null && !quiet) {
                ofServerThread.addFirst(heard); // the others sleep when they are done with theirs
            }
            final Area[] loud = ofServerThread.isEmpty() ? NONE : ofServerThread.toArray(new Area[0]);
            final AreaWork work = new AreaWork(others.toArray(new Area[0]), loud, parallel && UNLOADS.on() ? levels : List.of(), new ChunkWork(ChunkWork.of(levels)), loud.length == 0 && isLess(others, crowded.isEmpty() ? LITTLE_NANOS : CHEAP_NANOS));
            final boolean shares = !quiet && heard == null && (!SLEEP.on() || others.size() + Math.min(1, loud.length) > 1 && (loud.length != 0 || !isLess(others, LITTLE_NANOS)));
            if (shares != shared) {
                shared = shares;
                if (several && shares) {
                    Crew.hold();
                } else {
                    Crew.release();
                }
            }
            Timings.end(Timings.Phase.AREA_FRONT, start);
            start = Timings.start();
            weft.world.TicketTurn.over();
            Areas.begin(parallel, true);
            if (several) {
                PluginTurns.tick(server.getTickCount());
            }
            if (parallel) {
                final long x15xsharedbegin = weft.Timings.start(); Shared.begin(levels); weft.Timings.end(weft.Timings.Phase.X_SHARED_BEGIN, x15xsharedbegin);
                final long x15h = Timings.start(); Tape.handOver(); Timings.end(Timings.Phase.X_HAND_OVER, x15h);
            }
            Timings.end(Timings.Phase.AREA_SHARE, start);
            final long[] expected = Trace.ON ? java.util.Arrays.stream(work.areas).mapToLong(Area::forecast).toArray() : null;
            Timings.startAreas();
            Trace.startAreas();
            final long begun = System.nanoTime();
            beside = true;
            try {
                try {
                    work.run();
                } finally {
                    Timings.endAreas(work.nanos(), work.longest());
                    LaneStats.areas(System.nanoTime() - begun, Crew.parallelism(), work.nanos());
                    weft.lane.LongWaits.endTick(server.getTickCount());
                    HandOver.endAreas();
                }
                weft.engine.LongTicks.areas(() -> describe(crowded, loud, work.areas));
                if (parallel) {
                    Tape.handOver(); // and the other way round: what the areas have sent comes before what this thread sends to the same players from now on
                }
                work.rethrow();
                if (trial != null) {
                    trial.gain(Crew.parallelism()).measured(false, trial.cost - trial.drained);
                    trial = null;
                }
                for (final Area area : crowded) { // everybody together, one after the other. For what the turns can see nothing is different: all areas are still beside each other
                    final long x15c = Timings.start(); guard(area.level, () -> { runCrowded(area); if (Fault.ON) Fault.inArea("crowded"); }); Timings.end(Timings.Phase.X_CROWDED, x15c);
                }
                guard(server.overworld(), work::rest);
            } finally {
                for (int i = 0; i < crowded.size(); ++i) { // also those that did not get so far
                    crowded.get(i).crowded = crowded.get(i).onItsOwn = false;
                }
                beside = false;
                start = Timings.start();
                Shared.end();
                Timings.end(Timings.Phase.AREA_SHARE, start);
            }
            Route.count(quiet, heard != null, !crowded.isEmpty());
            if (Trace.ON) {
                Trace.endAreas(server.getTickCount(), work.areas, expected);
            }
        } finally {
            if (shared && PacketRound.isLikely()) {
                Crew.expectWork(AWAKE_NANOS);
            } else {
                Crew.release();
            }
        }
        for (final ServerLevel level : levels) {
            final long x15e = Timings.start(); guard(level, () -> { if (Fault.ON) Fault.inArea("end"); end(level, hasTimeLeft); }); Timings.end(Timings.Phase.X_LEVEL_END, x15e);
        }
        guard(server.overworld(), AreaRun::arrivals);
        Areas.end();
        for (final ServerLevel level : whole) {
            Areas.begin(false);
            guard(level, () -> level(level, hasTimeLeft));
            Areas.end();
        }
    }

    /** Whether all of these together took less time than this: then the server thread runs them before another thread is awake. */
    private static boolean isLess(final List<Area> areas, final long nanos) {
        long sum = 0L;
        for (int i = 0; i < areas.size(); ++i) {
            sum += areas.get(i).cost;
        }
        return CHEAP.on() && trial == null && sum < nanos;
    }

    /** For {@link weft.engine.LongTicks}: the areas that took more than 5 ms, who ran them and why. */
    private static String describe(final List<Area> crowded, final Area[] loud, final Area[] others) {
        final StringBuilder text = new StringBuilder(trial == null ? "" : " (one thread runs what a team could)");
        text.append(" (").append(FullMachine.percent()).append(" % of the time without a processor").append(FullMachine.isFull() ? ", no team)" : ")");
        for (final Area area : crowded) {
            text.append(String.format(java.util.Locale.ROOT, "; a crowd of %d comes next, %s", area.players().size(), area.loud));
        }
        for (final Area[] areas : new Area[][] {loud, others}) {
            for (final Area area : areas) {
                if (area.cost > 5_000_000L) {
                    text.append(String.format(java.util.Locale.ROOT, "; %s%d players and %d entities, %.0f ms on thread %d and %.0f ms on %d, %s", areas == loud ? "loud, " : "", area.players().size(), area.entityCount(),
                        area.took / 1.0E6, area.ranOn, area.tookSecond / 1.0E6, area.secondOn, area.loud));
                }
            }
        }
        return text.toString();
    }

    private static final Switch CHEAP = Switch.of("areas.cheap", true);
    /** Beside a crowd: the way to another thread and back. */
    private static final long CHEAP_NANOS = 25_000L;
    /** All there is in the tick, as on a server where nobody is online: threads that wait awake for it would cost several times as much as it does. */
    private static final long LITTLE_NANOS = Long.getLong("weft.areas.littleMicros", 1_000L) * 1_000L;

    private static void guard(final ServerLevel level, final Runnable task) {
        try {
            task.run();
        } catch (final Throwable thrown) {
            if (!OneThread.takes(thrown)) {
                throw crash(level, thrown);
            }
        }
    }

    static ReportedException crash(final ServerLevel level, final Throwable thrown) {
        final CrashReport report = CrashReport.forThrowable(thrown, "Exception ticking world");
        level.fillReportDetails(report);
        return new ReportedException(report);
    }

    /** The areas of these levels, the dearest of the last tick first. {@link AreaMap#nowhere} is not there: it is no land, so who is in it can be near to anybody. */
    private static Area[] sorted(final List<ServerLevel> levels) {
        int size = 0;
        for (final ServerLevel level : levels) {
            size += level.weft$areas.slate.count - 1;
        }
        final long[] keys = new long[size]; // the cost in the upper bits, and below which one it is: the objects are not looked at
        int next = 0;
        for (final ServerLevel level : levels) {
            final Slate slate = level.weft$areas.slate;
            for (int i = 0; i < slate.count - 1; ++i) {
                keys[next] = -Math.min(slate.costs[i], MOST_NANOS) << PLACE_BITS | next++;
            }
        }
        Arrays.sort(keys);
        final Area[] sorted = new Area[size];
        for (int i = 0; i < size; ++i) {
            int place = (int)(keys[i] & (1L << PLACE_BITS) - 1L);
            for (final ServerLevel level : levels) {
                if (place < level.weft$areas.slate.count - 1) {
                    sorted[i] = level.weft$areas.all().get(place);
                    break;
                }
                place -= level.weft$areas.slate.count - 1;
            }
        }
        return sorted;
    }

    /**
     * An area so dear that all others would be done long before it: a {@link Team} runs its turns when the others are done, if that is faster than one thread beside them. How much faster
     * it is, {@link TeamGain} finds out. Only without {@link Route}, see {@link #takeRouted}.
     *
     * @param areas the dearest first
     * @return the first ones of them
     */
    private static List<Area> takeCrowded(final Area[] areas, final List<ServerLevel> levels) {
        if (areas.length == 0 || !Team.isWorthwhile()) {
            return List.of();
        }
        final int threads = Crew.parallelism();
        final List<Area> crowded = new ArrayList<>(1);
        double rest = 0.0;
        for (final ServerLevel level : levels) {
            rest += level.weft$areas.slate.allCosts();
        }
        while (crowded.size() < areas.length) { // of the others only the numbers in the slates are looked at
            final Area first = areas[crowded.size()];
            final double beside = Math.max(first.took, rest / threads);
            rest -= first.cost;
            final Area second = crowded.size() + 1 < areas.length ? areas[crowded.size() + 1] : null;
            final double next = second == null ? 0.0 : second.level.weft$areas.slate.costs[second.index];
            if (!Team.ALWAYS && first.cost < LEAST_CROWDED || !Team.isLarge(first)) {
                break;
            }
            if (Team.ALWAYS) {
                first.crowded = true;
                first.route.shareAll();
                crowded.add(first);
                continue;
            }
            final TeamGain gain = first.gain(threads);
            gain.next(first.cost - first.drained);
            // The server thread runs it anyway and nobody waits for it: then each kind of work is compared on its own, see Worth.
            final boolean onItsOwn = areas.length == 1 && (first.isLoud() || gain.isLow());
            if (onItsOwn) {
                if ((MinecraftServer.currentTick & 63) == 0) {
                    break; // calls are only counted while areas ask
                }
            } else {
                if (first.cost / gain.expected() + Math.max(next, rest / threads) > 0.95 * beside) {
                    break;
                }
                if (gain.isTrial() && !gain.wantsTeam()) {
                    trial = first;
                    break;
                }
            }
            first.crowded = true;
            first.route.shareAll();
            first.onItsOwn = onItsOwn;
            crowded.add(first);
        }
        return crowded;
    }

    /** The one in which nothing is left to share, from {@link #takeRouted} to the areas. Main thread. */
    @Nullable
    private static Area heard;
    /** {@link Crew#woken} when they were sent away. */
    private static long wokenBefore;
    /** So many of the dearest areas are looked at. */
    private static final int MOST_ROUTED = 8;

    /**
     * The same by {@link Route}: what several threads share in an area follows from what is in it and who listens. If nothing is shared in one large area because of that it is {@link #heard}: the server thread runs it, and
     * the others at most what is somewhere else. Where there are several of these, {@link Allot} says who runs them, as they can run beside each other.
     */
    private static List<Area> takeRouted(final Area[] areas, final List<ServerLevel> levels) {
        heard = null;
        Route.look();
        final int looked = Math.min(areas.length, MOST_ROUTED);
        int shares = 0; // a bit each
        int silent = 0;
        for (int i = 0; i < looked; ++i) {
            if (Route.isLarge(areas[i])) {
                shares |= areas[i].route.decide(areas[i]) ? 1 << i : 0;
                silent |= areas[i].route.isHeard() ? 1 << i : 0;
            }
        }
        double server = 0.0;
        double rest = 0.0;
        for (final ServerLevel level : levels) {
            rest += level.weft$areas.slate.allCosts();
        }
        if (Integer.bitCount(silent) == 1) {
            heard = areas[Integer.numberOfTrailingZeros(silent)];
            server = heard.cost;
            rest -= server;
        }
        if (shares == 0 || FullMachine.isFull()) {
            return List.of();
        }
        final List<Area> crowded = new ArrayList<>(1);
        for (int i = 0; i < looked; ++i) {
            final Area area = areas[i];
            if (area == heard) {
                continue;
            }
            final double all = rest;
            rest -= area.cost;
            final Area second = i + 1 < areas.length ? areas[i + 1] : null;
            final double next = second == null || second == heard ? 0.0 : second.level.weft$areas.slate.costs[second.index];
            if ((shares & 1 << i) == 0 || areas.length > 1 && !isCrowd(area.cost, area.route.gain(), all, next, server, Crew.given(), area.crowdedAt == MinecraftServer.currentTick - 1)) {
                break;
            }
            area.crowded = true;
            area.crowdedAt = MinecraftServer.currentTick;
            crowded.add(area);
        }
        return crowded;
    }

    /**
     * Whether several threads are done sooner if they come to this area together after all others, than if one of them runs it beside the others. Then it lasts as long as both its halves do: another thread can have the
     * second one, but only when the first one is over.
     *
     * @param cost   of both halves
     * @param all    of all areas from this one on
     * @param next   of the dearest one behind it
     * @param server what the server thread has to run itself
     * @param before whether they did so in the last tick: its cost is only guessed from what they needed, and it should not change from tick to tick
     */
    static boolean isCrowd(final double cost, final double gain, final double all, final double next, final double server, final int threads, final boolean before) {
        return cost / gain + Math.max(server, Math.max(next, (all - cost) / threads)) <= (before ? 1.05 : 0.95) * Math.max(server, Math.max(cost, all / threads));
    }

    private static void runCrowded(final Area area) {
        final long before = area.cost;
        final double firstHalf = before == 0L ? 1.0 : (double)area.took / before; // as one thread had it last
        final long start = Timings.start();
        final long clock = Team.clockNanos;
        final long work = Team.workNanos;
        Timings.startAreas();
        Areas.askInPass(false); // nobody else runs, but in the turns
        halvesDone = false;
        try {
            run(Here.now(), area, false, false); // its packets wait for the end of the tick, there the main thread does not have to hurry
        } finally {
            weft.net.TapeStrips.sendKept(); // if something has failed
            Areas.askInPass(true);
            weft.world.LoopAhead.end(area);
            Crew.keep(0);
            Timings.endCrowded(start, Team.workNanos - work - (Team.clockNanos - clock));
        }
        if (area.onItsOwn) {
            return;
        }
        if (Route.isOn()) {
            area.cost = (long)(area.cost * area.route.gain()); // as one thread would need for it
            area.took = (long)(area.cost * firstHalf);
            area.tookSecond = area.cost - area.took;
            area.level.weft$areas.slate.write(area);
            return;
        }
        final TeamGain gain = area.gain(Crew.parallelism());
        gain.measured(true, area.cost);
        area.cost = gain.isTrial() && before != 0L ? before : (long)(area.cost * gain.known());
        area.took = (long)(area.cost * firstHalf);
        area.tookSecond = area.cost - area.took;
        area.level.weft$areas.slate.write(area);
    }

    /** What happens for the whole level, before its areas. They are all at rest. */
    private static void front(final ServerLevel level) {
        final AreaMap map = level.weft$areas;
        if (!Areas.divides(level)) {
            map.front(); // all of it comes later, in Paper's order
            return;
        }
        level.weft$front();
        map.runsNormally = level.tickRateManager().runsNormally();
        if (map.runsNormally) {
            raids(level);
        }
        level.getChunkSource().weft$beforeAreas(ChunkWork.isOn(level));
        final long start = Timings.start();
        map.front();
        level.getChunkSource().chunkMap.weft$numbers.begin();
        Timings.end(Timings.Phase.AREA_FRONT, start);
        level.getChunkSource().weft$beforeChunks();
        map.isAwake = level.weft$isAwake();
        if (map.isAwake) {
            if (map.runsNormally) {
                dragonFight(level);
            }
            beforeEntities(level);
        }
        final long prepare = Timings.start();
        final List<Area> areas = map.all();
        final Slate slate = map.slate;
        map.seed = level.random.nextLong();
        map.subTicks = level.weft$subTicks();
        for (int i = 0; i < slate.count; ++i) {
            if (slate.ids[i] != 0) { // in the order of the areas
                areas.get(i).giveEntityIds(slate.ids[i]);
                slate.ids[i] = 0;
            }
        }
        map.rows = slate.allRows();
        slate.forgetTicked();
        map.nowhere().seed(map.seed); // it does not always run, but somebody can arrive there
        map.nowhere().readSlate(map);
        Budgets.give(level, slate, MinecraftServer.currentTick);
        Timings.end(Timings.Phase.AREA_FRONT, prepare);
    }

    /** What happens for the whole level after its areas. */
    private static void end(final ServerLevel level, final BooleanSupplier hasTimeLeft) {
        final AreaMap map = level.weft$areas;
        final Area nowhere = map.nowhere();
        nowhere.cost = nowhere.took = 0L;
        map.slate.costs[nowhere.index] = 0L;
        if (!nowhere.isIdle()) {
            run(Here.now(), nowhere, false, false);
        }
        final long start = Timings.start();
        if (map.tablesWait) {
            map.tablesWait = false;
            for (final Area area : map.all()) {
                if (area.table() != null && !area.table().isUpToDate()) {
                    area.table().catchUp(); // what others have left there after its loop. At the next front it can be another area
                    map.slate.write(area);
                }
            }
        }
        level.weft$subTicks(map.slate.lastSubTick());
        Budgets.takeBack(level, map.slate);
        ticked += map.slate.allTicked();
        map.time = null;
        level.spigotConfig.currentPrimedTnt = 0;
        if (!level.explosionDensityCache.isEmpty()) {
            level.explosionDensityCache.clear();
        }
        level.weft$endHandling();
        Timings.end(Timings.Phase.AREA_END, start);
        level.getChunkSource().weft$unload(hasTimeLeft);
        Lane.over();
    }

    /**
     * The connection of a player ticks with his area, all others when the levels are done. By whoever runs the area, before anything else, in the order in which Paper ticks them.
     */
    private static void takeConnections(final Area area) {
        final List<ServerPlayer> players = area.players;
        if (players.isEmpty() || area == area.level.weft$areas.nowhere()) {
            area.forgetOrder();
            return;
        }
        int last = 0;
        boolean sorted = true;
        final ServerPlayer[] inOrder = ORDER.on() ? area.inOrder(players) : null; // as they were sorted in the last tick
        for (int i = 0; i < players.size(); ++i) {
            final ServerPlayer player = inOrder == null ? players.get(i) : inOrder[i];
            final ServerGamePacketListenerImpl listener = player.connection;
            if (listener == null || listener.player != player || player.isRemoved() || player.weft$area == null || player.weft$area.current() != area) {
                continue;
            }
            final Connection connection = listener.connection;
            if (connection.weft$place == 0 || !connection.isConnected() || connection.getPacketListener() != listener) {
                continue; // the server does not tick those that are not in its list
            }
            area.connections.add(connection);
            sorted &= connection.weft$place > last;
            last = connection.weft$place;
        }
        if (!sorted) {
            area.connections.sort(Comparator.comparingInt(connection -> connection.weft$place));
            if (ORDER.on() && area.connections.size() == players.size()) {
                area.keepOrder(players);
            }
        }
    }

    /** Main thread, after the levels: whether areas have done this for so many connections, all that there are, and nobody is gone. */
    public static boolean haveTicked(final int connections) {
        return tickedAt == MinecraftServer.currentTick && ticked == connections;
    }

    // ---- saving

    /**
     * Something of an area is due to be saved, a chunk or a player: its area does it at the end of its next tick, so the saves of many areas run at the same time and beside
     * everything else. Server thread, while no area runs.
     *
     * @param save finds out itself whether there is still something to save
     * @return false if there is no such area: then the caller saves it now
     */
    public static boolean saveLater(@Nullable final Area area, final Runnable save) {
        if (area == null || beside || !SAVES.on() || !Areas.divides()) {
            return false;
        }
        final Area now = area.current();
        if (!now.ownsLists() || !now.level.weft$areas.isDivided() || now == now.level.weft$areas.nowhere()) {
            return false;
        }
        now.saves.add(save);
        return true;
    }

    /** Whoever runs the area, or the server thread at the front. */
    static void save(final Area area) {
        if (area.saves.isEmpty()) {
            return;
        }
        final long start = Timings.start();
        final Here here = Here.now();
        for (int i = 0; i < area.saves.size(); ++i) {
            if (here.area != null) {
                Lane.between(here);
            }
            area.saves.get(i).run();
        }
        area.saves.clear();
        Timings.end(Timings.Phase.SAVING, start);
    }

    // ---- arrivals

    /**
     * An entity got into an area while areas run, by the main thread: into one that is not the caller's, or into another level. If its new area has had its tick, it would miss its turn, and if not, the order
     * of the areas would decide whether it has a second one. So the area passes it over, and it has its turn at the end if Paper would give it one.
     */
    static void arrived(final Entity entity, final boolean again) {
        if (!inRound && (entity.weft$lastTurn != MinecraftServer.currentTick || again)) {
            entity.weft$lastTurn = MinecraftServer.currentTick;
            ARRIVALS.add(entity);
        }
    }

    /** An entity gets into the lists of another level. Before {@link #changedLevel}, and before anything is written to {@code weft$lastTurn}. */
    static void leaves(final Entity entity, final ServerLevel from) {
        leftId = entity.getId();
        left = from;
        hadTurn = entity.weft$lastTurn == MinecraftServer.currentTick;
        AGAIN.remove(entity);
    }

    /**
     * An entity has come into another level, by its own turn or by that of somebody else. In Paper its number of turns in this tick depends on the order of the levels: it has had one if
     * the level it was in has had its loop, and gets one if the loop of the new level is still to come. Here the areas of both levels may be anywhere in their ticks. So nobody gives
     * it a turn now, and what it would have in Paper comes at the end. One that it has had too early can not be taken back, only the next one left out.
     */
    public static void changedLevel(final Entity entity, final ServerLevel to) {
        final Here here = beside && !inRound ? Here.orNull() : null;
        if (here == null || here.area == null) {
            return;
        }
        final ServerLevel from = leftId == entity.getId() ? left : null;
        left = null;
        final int now = here.area.step == Area.CONNECTIONS ? Integer.MAX_VALUE : order(here.area.level); // the connections come after all levels
        final int target = order(to);
        final boolean missed = from != null && !hadTurn && order(from) < now;
        final boolean early = from != null && hadTurn && order(from) > now; // counts as the one that it would have here
        final boolean again = !early && (target > now || target == now && here.area.step == Area.BEFORE_ENTITIES);
        if (!to.weft$areas.isDivided()) { // it has a loop of its own when all this is over
            entity.weft$lastTurn = MinecraftServer.currentTick - (missed || again ? 1 : 0);
            return;
        }
        entity.weft$lastTurn = MinecraftServer.currentTick;
        if (missed) {
            ARRIVALS.add(entity);
        }
        if (again) {
            AGAIN.add(entity);
        }
    }

    private static int order(final ServerLevel wanted) {
        int order = 0;
        for (final ServerLevel level : MinecraftServer.getServer().getAllLevels()) {
            if (level == wanted) {
                break;
            }
            ++order;
        }
        return order;
    }

    private static void arrivals() {
        left = null;
        arrivals(ARRIVALS);
        arrivals(AGAIN);
    }

    private static void arrivals(final List<Entity> entities) {
        for (int i = 0; i < entities.size(); ++i) { // a turn can bring more
            final Entity entity = entities.get(i);
            if (entity.isRemoved() || !(entity.level() instanceof final ServerLevel level) || !level.weft$areas.isDivided() || entity.weft$area == null
                || !level.weft$areas.isAwake || !entity.weft$area.current().entities().contains(entity)) {
                continue;
            }
            final Here here = Here.now();
            final Area area = entity.weft$area.current();
            here.enter(area);
            here.turn.begin(entity, HashCommon.murmurHash3(area.entitySeed()));
            try {
                level.weft$turn(entity);
            } finally {
                here.turn.end();
                here.leave();
                level.weft$areas.slate.write(area);
                level.weft$subTicks(area.subTicks); // else the next tick gives out the same numbers again
            }
        }
        entities.clear();
    }

    /** For {@link PacketRound}, main thread. */
    static void beginBeside() {
        beside = inRound = true;
    }

    static void endBeside() {
        beside = inRound = false;
        left = null;
    }

    /** While areas run beside the main thread, it must not let the chunk system change them between two of its own turns. */
    public static boolean isBeside() {
        return beside;
    }

    // ---- an area

    /**
     * The tick of an area of a divided level. Whoever calls this runs it; whatever happens, it is at rest afterwards.
     *
     * @param later whether {@link #second} comes later, if there is something to do in it
     * @param early whether it ends with the packets that have come for its players until then
     * @return whether the second half still has to come
     */
    static boolean run(final Here here, final Area area, final boolean later, final boolean early) {
        final long start = System.nanoTime();
        final long others = Lane.othersNanos();
        final long drawn = weft.Picture.start();
        final AreaMap map = area.level.weft$areas;
        Counts.begin();
        here.enter(area);
        area.tape = Tape.here();
        area.loud.begin(here);
        HandOver.begin(here);
        final TurnState state = Shared.isShared() ? TurnState.now() : null;
        if (state != null) {
            state.area = area.areaState();
        }
        area.handlingTick = true;
        area.step = Area.BEFORE_ENTITIES;
        area.seed(map.seed);
        area.readSlate(map);
        boolean opens = false;
        Trace.begin(here, area);
        try {
            final long x15t = Timings.start();
            if (map.time != null) {
                map.time.send(area.players);
            }
            Timings.end(Timings.Phase.X_TIME, x15t);
            final long x15k = Timings.start();
            final boolean front = area.crowded && area.route.sharesFront(); // else they come only for the second halves
            final boolean keeps = front && weft.net.ChunkSends.areBeside() && (Route.isOn() || !area.isLoud()); // where it is loud the server thread is with the plugins for most of the time
            if (keeps && ALONG.on()) {
                Crew.keep(Crew.teamSize() - 1); // so that they are awake when the loader begins
            }
            if (front && ALONG.on()) {
                weft.world.LoaderPass.along(() -> takeConnections(area), true); // nobody asks for them before the entities are done
                weft.world.LoaderPass.along(() -> weft.net.TrackerPass.ahead(area), false);
            } else {
                takeConnections(area);
            }
            Timings.end(Timings.Phase.X_TAKE_CONNECTIONS, x15k);
            if (map.runsNormally && !area.level.isDebug()) {
                area.beginWork(here);
                weft.world.LoopAhead.begin(area);
                area.scheduledTicks.run(here, () -> scheduledTicks(Here.now(), area)); // the main thread can do such a part, see Phase
            }
            Counts.mark(Timings.Phase.SCHEDULED_TICKS);
            Trace.mark(area, 2);
            final long x15w = Timings.start();
            if (front && weft.net.ChunkSends.areBeside()) {
                if (keeps) {
                    Crew.keep(Crew.teamSize() - 1); // from here on there is always something for them
                }
                if (map.isAwake) {
                    Team.planAhead(area); // it takes one of them longer than anything else before the turns
                }
            }
            Timings.end(Timings.Phase.X_KEEP, x15w);
            if (Fault.ON) Fault.inArea(area.crowded ? "plan" : "area");
            area.beginWork(here);
            final long loader = Timings.start();
            area.level.moonrise$getPlayerChunkLoader().weft$tick(area.players());
            weft.world.LoaderPass.endAlong();
            Timings.end(Timings.Phase.CHUNK_LOADER, loader);
            Counts.mark(Timings.Phase.CHUNK_LOADER);
            Trace.mark(area, 3);
            area.chunkTicks.run(here, () -> areaChunks(Here.now(), area));
            Counts.mark(Timings.Phase.BROADCAST);
            here.turn.end();
            Trace.mark(area, 4);
            final long tracker = Timings.start();
            if (area.crowded) {
                final boolean byTeam = weft.net.TrackerPass.isBeside(area);
                final long began = System.nanoTime();
                area.level.getChunkSource().chunkMap.weft$track(here, area);
                weft.net.TrackerPass.over(area, byTeam, System.nanoTime() - began);
            } else {
                area.level.getChunkSource().chunkMap.weft$track(here, area);
            }
            Timings.end(Timings.Phase.TRACKER, tracker);
            if (front && !area.route.shares(Route.TURNS)) {
                Crew.keep(0); // the server thread runs the turns, and nobody has anything to do meanwhile
            }
            if (Fault.ON) Fault.inArea(area.crowded ? "tracked" : "later");
            final long x15s = Timings.start();
            if (area.crowded && map.isAwake) {
                Team.soon(area);
            }
            Timings.end(Timings.Phase.X_SOON, x15s);
            Counts.mark(Timings.Phase.TRACKER);
            Trace.mark(area, 5);
            if (map.runsNormally) {
                area.beginWork(here);
                area.blockEventTicks.run(here, () -> blockEvents(Here.now(), area));
            }
            here.turn.end();
            area.handlingTick = false;
            Counts.mark(Timings.Phase.BLOCK_EVENTS);
            Trace.mark(area, 6);
            weft.world.TicketTurn.over();
            area.step = Area.ENTITIES;
            if (map.isAwake) {
                entities(here, area);
                Counts.mark(Timings.Phase.ENTITIES);
                Trace.mark(area, 7);
                if (!area.crowded || later || !besidePlayers(here, area)) {
                    ownBlockEntities(here, area);
                }
            }
            Trace.mark(area, 8);
            Counts.mark(Timings.Phase.BLOCK_ENTITIES);
            opens = later && !(area.connections.isEmpty() && area.saves.isEmpty());
            if (!opens) {
                rest(here, area, early);
                Trace.mark(area, 9);
            }
        } finally {
            Trace.end(here, area);
            here.turn.end();
            area.handlingTick = false;
            if (!opens) {
                area.connections.clear();
            }
            if (state != null) {
                state.area = null;
            }
            here.leave();
            if (!here.ofAreaThread) {
                Lane.over();
            }
            area.loud.pause(here);
            if (!opens) {
                area.loud.end();
            }
            area.took = area.cost = System.nanoTime() - start - others(here, others);
            if (weft.lane.LaneTrace.ON && area.cost > 1_000_000L) weft.lane.LaneTrace.time(here.ofAreaThread ? "dear area on an area thread" : "dear area on the server thread", area.cost);
            weft.Picture.end(weft.Picture.Piece.AREA, (area.id & 0xFFFFF) << 1 | (area.crowded ? 1 : 0), drawn);
            area.startedAt = start;
            area.ranOn = Crew.slot();
            area.tookSecond = 0L;
            area.writeSlate(map);
        }
        return opens;
    }

    /** What Paper does when all levels are done, for the players of the area: its second half. */
    private static void rest(final Here here, final Area area, final boolean early) {
        area.step = Area.CONNECTIONS;
        if (Fault.ON) Fault.inArea("rest");
        if (!area.connections.isEmpty()) {
            connections(here, area);
        }
        Counts.mark(Timings.Phase.CONNECTIONS);
        save(area);
        Counts.mark(Timings.Phase.SAVING);
        area.drained = 0L;
        area.loud.pause(here);
        if (early) {
            final long start = System.nanoTime();
            final long packets = Timings.start();
            PacketRound.drain(here, area, null);
            Timings.end(Timings.Phase.AREA_PACKETS, packets);
            Counts.mark(Timings.Phase.AREA_PACKETS);
            area.drained = System.nanoTime() - start;
        }
    }

    /** How long the server thread has done something for others since then, if it runs the area. */
    private static long others(final Here here, final long before) {
        return here.ofAreaThread ? 0L : Lane.othersNanos() - before;
    }

    /** The second half of an area whose first one is over, by any thread. */
    static void second(final Here here, final Area area, final boolean early) {
        final long start = System.nanoTime();
        final long others = Lane.othersNanos();
        area.loud.begin(here);
        try {
            again(here, area, () -> rest(here, area, early));
        } finally {
            area.loud.pause(here);
            area.loud.end();
            area.connections.clear();
            area.secondOn = Crew.slot();
            area.secondAt = start;
            area.cost += area.tookSecond = System.nanoTime() - start - others(here, others);
            area.level.weft$areas.slate.seconds[area.index] = area.tookSecond;
        }
    }

    /** An area whose turns are over is there for something else once more. */
    static void again(final Here here, final Area area, final Runnable task) {
        Counts.begin();
        HandOver.begin(here);
        here.enter(area);
        final Tape tape = Tape.here();
        if (area.tape != tape) { // another thread has had it before
            if (area.tape != null && !area.players.isEmpty()) {
                Tape.handOver(area.tape);
            }
            area.tape = tape;
        }
        final TurnState state = TurnState.now();
        state.area = area.areaState();
        try {
            task.run();
        } finally {
            here.turn.end();
            state.area = null;
            here.leave();
            if (!here.ofAreaThread) {
                Lane.over();
            }
            area.level.weft$areas.slate.write(area);
        }
    }

    /** With random numbers of their own. */
    private static void ownBlockEntities(final Here here, final Area area) {
        area.beginWork(here);
        area.blockEntityTicks.run(here, () -> blockEntities(Here.now(), area));
        here.turn.end();
    }

    /**
     * The entities of a crowded area have had their turns, and its block entities come next, on the server thread: here the other threads begin with the second halves of players who are nowhere near
     * one, see {@link PlayerTurns#canGoBesideBlocks}. {@link #connections} finds them done.
     *
     * @return whether the block entities have run
     */
    private static boolean besidePlayers(final Here here, final Area area) {
        if (area.connections.isEmpty() || !PlayerTurns.canGoBesideBlocks(area)) {
            weft.net.TapeStrips.sendKept();
            return false;
        }
        final long start = Timings.start();
        blocksTook = -1L;
        halves(here, area, () -> {
            final long began = System.nanoTime();
            try {
                ownBlockEntities(here, area);
            } finally {
                area.step = Area.CONNECTIONS;
                blocksTook = System.nanoTime() - began;
            }
        });
        if (blocksTook < 0L) {
            weft.net.TapeStrips.sendKept();
            return false; // no team wants to run in this tick
        }
        Timings.end(Timings.Phase.CONNECTIONS, start + blocksTook);
        halvesDone = true;
        return true;
    }

    private static void areaChunks(final Here here, final Area area) {
        if (area.crowded) {
            final long x15b = Timings.start();
            weft.net.TrackerPass.begin(area); // the other threads begin with the tracker
            area.view().keepAhead(false); // if they do not
            Timings.end(Timings.Phase.X_TRACKER_BEGIN, x15b);
            if (area.level.weft$areas.isAwake && !weft.net.ChunkSends.areBeside()) {
                Team.planAhead(area); // and one of them with the plan of the turns
            }
        }
        long start = Timings.start();
        area.level.getChunkSource().weft$tickArea(here, area);
        final long x15o = Timings.start();
        weft.net.ChunkSends.over();
        Timings.end(Timings.Phase.X_SENDS_OVER, x15o);
        Timings.end(Timings.Phase.CHUNK_LOOP, start);
        Counts.mark(Timings.Phase.CHUNK_LOOP);
        start = Timings.start();
        area.level.getChunkSource().weft$broadcast(area);
        Timings.end(Timings.Phase.BROADCAST, start);
    }

    /** Whether the second halves of the crowded area whose tick this is have been in a team already. Main thread. */
    private static boolean halvesDone;
    private static boolean halvesByTeam;
    private static long halvesBegan;
    /** Nanoseconds of its block entities, or -1 if they have not run yet. */
    private static long blocksTook;

    /** The second halves of a crowded area that several threads can run. {@link #connections} does the rest. */
    private static void halves(final Here here, final Area area, @Nullable final Runnable blocks) {
        halvesBegan = System.nanoTime();
        halvesByTeam = false;
        endsInTurns = END.on();
        if (endsInTurns) {
            Arrays.fill(ENDED, 0);
            NOT_ENDED.clear();
        }
        try {
            halvesByTeam = PlayerTurns.run(here, area, blocks);
        } finally {
            endsInTurns = false;
        }
    }

    /** The second half of the players, as in {@code ServerConnectionListener.tick}, and what is sent to them at the end of the tick. */
    private static void connections(final Here here, final Area area) {
        final long start = Timings.start();
        final long seed = connectionSeed(area);
        final boolean ended = area.crowded && END.on();
        if (area.crowded && !halvesDone) {
            halves(here, area, null);
        }
        final boolean byTeam = area.crowded && halvesByTeam;
        final long began = area.crowded ? halvesBegan : 0L;
        final boolean done = byTeam && PlayerTurns.areAllDone(area.connections.size());
        List<Connection> left = area.connections;
        if (ended) {
            int over = 0;
            for (int i = 0; i < ENDED.length; i += APART) {
                over += ENDED[i];
            }
            if (byTeam && over + NOT_ENDED.size() == left.size()) { // else somebody has had no turn
                NOT_ENDED.sort(Comparator.comparingInt(connection -> connection.weft$place));
                left = NOT_ENDED;
                area.ticked += over;
            }
        }
        connections(here, area, left, 0, seed, ended, byTeam, done);
        NOT_ENDED.clear();
        if (area.crowded) {
            PlayerTurns.over(area, byTeam, System.nanoTime() - began);
        }
        Timings.end(Timings.Phase.CONNECTIONS, start);
    }

    private static void connections(final Here here, final Area area, final List<Connection> connections, final int from, final long seed, final boolean ended, final boolean byTeam, final boolean done) {
        for (int i = from; i < connections.size(); ++i) {
            final Connection connection = connections.get(i);
            if (ended && connection.weft$tickedAt == MinecraftServer.currentTick) {
                ++area.ticked;
                continue;
            }
            if (HandOver.isDue(here)) {
                final int next = i;
                HandOver.rest(here, () -> connections(Here.now(), area, connections, next, seed, ended, byTeam, done));
                return;
            }
            Lane.between(here);
            if (!(connection.getPacketListener() instanceof final ServerGamePacketListenerImpl listener) || PluginTurns.isOfPlugin(connection, listener)) {
                continue; // he was kicked or put into the configuration phase meanwhile, or is for the main thread
            }
            final ServerPlayer player = listener.player;
            if (!Here.runs(player)) {
                continue; // a listener has taken him to another area, where somebody else may write him now. The server thread ticks his connection when the levels are done
            }
            here.turn.begin(player, seed);
            try {
                connection.weft$tickedAt = MinecraftServer.currentTick;
                if (!done && !(byTeam && listener.weft$rested == MinecraftServer.currentTick && connection.isConnected())) { // most are done, but not those whom PlayerCalls has left
                    MinecraftServer.getServer().getConnection().weft$tick(connection);
                }
                listener.chunkSender.sendNextChunks(player);
                if (!listener.weft$resumesWithTape()) { // else he is flushed with all others when the tick is over
                    listener.resumeFlushing();
                }
                if (connection.isConnected()) {
                    ++area.ticked;
                }
            } finally {
                here.turn.end();
            }
        }
    }

    /**
     * Any thread, in the turn of a player: whether what the loop over the connections does after it belongs to the turn too, so that nobody has to go to the connection again ({@code crowd.end}).
     * If he is thrown out later in this tick, his connection is cleared away in the next one, as in Paper's loop when it is past him.
     */
    public static boolean endsInTurns() {
        return endsInTurns;
    }

    /** Any thread, at the end of a turn while {@link #endsInTurns}: whether nothing is left to do for this connection. */
    public static void ends(final Connection connection, final boolean all) {
        if (all) {
            connection.weft$tickedAt = MinecraftServer.currentTick;
            ++ENDED[Crew.slot() * APART];
        } else {
            synchronized (NOT_ENDED) {
                NOT_ENDED.add(connection);
            }
        }
    }

    /** For the turns of the connections of an area: the players add their ids. */
    public static long connectionSeed(final Area area) {
        return HashCommon.murmurHash3(~area.entitySeed());
    }

    // ---- a level that is one area

    /** One tick of one level. Main thread. */
    public static void level(final ServerLevel level, final BooleanSupplier hasTimeLeft) {
        final Here here = Here.now();
        final Area area = level.weft$areas.all().get(0);
        final boolean runsNormally = level.tickRateManager().runsNormally();
        final long start = System.nanoTime();

        level.weft$areas.front(); // main
        level.weft$front(); // main
        if (runsNormally) {
            if (!level.isDebug()) {
                run(here, area, AreaRun::scheduledTicks);
            }
            raids(level); // main
        }
        level.getChunkSource().weft$beforeAreas(false); // main, beside
        Lane.over();
        weft.net.TrackerPass.soon(level);
        run(here, area, AreaRun::chunks);
        run(here, area, AreaRun::tracker);
        level.getChunkSource().weft$unload(hasTimeLeft); // main, beside
        Lane.over();
        if (runsNormally) {
            run(here, area, AreaRun::blockEvents);
        }
        level.weft$endHandling();
        if (level.weft$isAwake()) {
            if (runsNormally) {
                dragonFight(level); // main
            }
            Team.soon(area);
            beforeEntities(level); // main
            run(here, area, AreaRun::entities);
            run(here, area, AreaRun::blockEntities);
        }
        if (!weft.team.PlayerTurns.soon(level.getServer())) {
            Crew.release();
        }
        area.cost = System.nanoTime() - start;
    }

    /** A step of an area. */
    @FunctionalInterface
    private interface Step {
        void run(Here here, Area area);
    }

    /** Whoever calls this runs the area for one step. Whatever happens, the area is at rest afterwards. */
    private static void run(final Here here, final Area area, final Step step) {
        here.enter(area);
        try {
            step.run(here, area);
        } finally {
            here.leave();
            Lane.over();
        }
    }

    // ---- main

    private static void raids(final ServerLevel level) {
        final long start = Timings.start();
        level.weft$tickRaids();
        Lane.over();
        Timings.end(Timings.Phase.RAIDS, start);
    }

    private static void dragonFight(final ServerLevel level) {
        if (level.getDragonFight() != null) {
            final long start = Timings.start();
            level.getDragonFight().tick();
            Lane.over();
            Timings.end(Timings.Phase.DRAGON_FIGHT, start);
        }
    }

    /** Which entities are active, and what their turns share. */
    private static void beforeEntities(final ServerLevel level) {
        final long start = Timings.start();
        io.papermc.paper.entity.activation.ActivationRange.activateEntities(level); // Paper - EAR
        level.weft$beforeEntities();
        Lane.over();
        Timings.end(Timings.Phase.ACTIVATION, start);
    }

    // ---- area

    private static void scheduledTicks(final Here here, final Area area) {
        final long start = Timings.start();
        area.level.weft$runScheduledTicks(area);
        Timings.end(Timings.Phase.SCHEDULED_TICKS, start);
    }

    /** Random ticks, spawning, changed blocks. */
    private static void chunks(final Here here, final Area area) {
        weft.net.TrackerPass.begin(area); // the other threads begin with the tracker
        Team.planAhead(area); // and one of them with the plan of the turns
        area.level.getChunkSource().weft$tickChunks(area);
    }

    private static void tracker(final Here here, final Area area) {
        area.level.getChunkSource().weft$track(area);
    }

    private static void blockEvents(final Here here, final Area area) {
        final long start = Timings.start();
        area.level.weft$runBlockEvents(here, area);
        Timings.end(Timings.Phase.BLOCK_EVENTS, start);
    }

    private static void entities(final Here here, final Area area) {
        final long start = Timings.start();
        if (area.ownsLists() && !area.crowded) {
            Team.alone(area, area.level::weft$turn);
        } else if (!Team.run(here, area)) {
            weft.net.TapeStrips.sendKept();
            Team.plain(area, 0L);
            final long began = System.nanoTime();
            Turns.forEach(area.level, area.entities(), area.level::weft$turn);
            Team.plain(area, began);
        }
        Timings.end(Timings.Phase.ENTITIES, start);
    }

    private static void blockEntities(final Here here, final Area area) {
        final long start = Timings.start();
        area.level.weft$tickBlockEntities(area);
        Timings.end(Timings.Phase.BLOCK_ENTITIES, start);
    }
}
