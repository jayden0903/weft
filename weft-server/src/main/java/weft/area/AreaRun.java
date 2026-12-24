package weft.area;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.HashCommon;
import java.util.ArrayList;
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
import weft.Switch;
import weft.Timings;
import weft.lane.Lane;
import weft.lane.LaneStats;
import weft.lane.PluginTurns;
import weft.net.Tape;
import weft.state.Shared;
import weft.state.TurnState;
import weft.team.PlayerTurns;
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

    /** Off: the server thread saves chunks and players, one after the other. */
    private static final Switch SAVES = Switch.of("areas.saves", true);
    /** For measurements: the tables and gates work as with several threads although there is only one, so that {@code -Dweft.ab} shows what that costs. */
    private static final Switch AS_MANY = Switch.of("areas.asmany", false);
    /** The main thread takes the areas whose turns call it most: to itself it does not have to call. Off: any. */
    private static final Switch MAINS = Switch.of("lane.mains", true);
    /** Below this much waiting in a tick it does not matter who runs an area. */
    private static final long LEAST_LANE = 20_000L;

    /** One thread runs this area in this tick to find out what a team is good for there, or null. Main thread. */
    @Nullable
    private static Area trial;
    /** Nanoseconds. What is cheaper is done before a team has a plan. */
    private static final long LEAST_CROWDED = 300_000L;

    private AreaRun() {
    }

    // ---- all levels

    /** One tick of all levels, instead of Paper's loop over them. Main thread. */
    public static void tick(final MinecraftServer server, final BooleanSupplier hasTimeLeft) {
        final boolean parallel = Crew.parallelism() > 1 || AS_MANY.on() || Team.ALWAYS;
        final List<ServerLevel> levels = new ArrayList<>();
        final List<ServerLevel> whole = new ArrayList<>(0);
        if (parallel) {
            Crew.hold();
        }
        try {
            for (final ServerLevel level : server.getAllLevels()) {
                guard(level, () -> {
                    server.weft$beforeLevel(level);
                    front(level);
                });
                (level.weft$areas.isDivided() ? levels : whole).add(level);
            }
            final long start = Timings.start();
            final List<Area> areas = sorted(levels);
            final List<Area> crowded = parallel ? takeCrowded(areas) : List.of();
            final AreaWork work = new AreaWork(areas.toArray(new Area[0]));
            server.getConnection().weft$forEach(AreaRun::giveToArea);
            Timings.end(Timings.Phase.AREA_FRONT, start);
            Areas.begin(parallel, true);
            if (parallel) {
                PluginTurns.tick(server.getTickCount());
                Shared.begin(levels);
                Tape.handOver();
            }
            Timings.startAreas();
            final long begun = System.nanoTime();
            beside = true;
            try {
                try {
                    work.run();
                } finally {
                    Timings.endAreas(work.nanos(), work.longest());
                    LaneStats.areas(System.nanoTime() - begun, Crew.parallelism(), work.nanos());
                }
                work.rethrow();
                if (trial != null) {
                    trial.gain(Crew.parallelism()).measured(false, trial.cost);
                    trial = null;
                }
                for (final Area area : crowded) { // everybody together, one after the other. For what the turns can see nothing is different: all areas are still beside each other
                    guard(area.level, () -> runCrowded(area));
                }
            } finally {
                beside = false;
                Shared.end();
            }
        } finally {
            Crew.release();
        }
        for (final ServerLevel level : levels) {
            guard(level, () -> end(level, hasTimeLeft));
        }
        guard(server.overworld(), AreaRun::arrivals);
        Areas.end();
        for (final ServerLevel level : whole) {
            Areas.begin(false);
            guard(level, () -> level(level, hasTimeLeft));
            Areas.end();
        }
    }

    private static void guard(final ServerLevel level, final Runnable task) {
        try {
            task.run();
        } catch (final Throwable thrown) {
            throw crash(level, thrown);
        }
    }

    private static ReportedException crash(final ServerLevel level, final Throwable thrown) {
        final CrashReport report = CrashReport.forThrowable(thrown, "Exception ticking world");
        level.fillReportDetails(report);
        return new ReportedException(report);
    }

    /** The areas of these levels, the dearest of the last tick first. {@link AreaMap#nowhere} is not there: it is no land, so who is in it can be near to anybody. */
    private static List<Area> sorted(final List<ServerLevel> levels) {
        final List<Area> areas = new ArrayList<>();
        for (final ServerLevel level : levels) {
            final List<Area> all = level.weft$areas.all();
            areas.addAll(all.subList(0, all.size() - 1));
        }
        areas.sort((a, b) -> Long.compare(b.cost, a.cost));
        return areas;
    }

    /**
     * An area so dear that all others would be done long before it: a {@link Team} runs its turns when the others are done, if that is faster than one thread beside them. How much faster
     * it is, {@link TeamGain} finds out.
     *
     * @param areas the dearest first. Those that are taken are not in there afterwards
     */
    private static List<Area> takeCrowded(final List<Area> areas) {
        trial = null;
        if (areas.isEmpty() || !Team.isWorthwhile()) {
            return List.of();
        }
        final int threads = Crew.parallelism();
        final List<Area> crowded = new ArrayList<>(1);
        double rest = 0.0;
        for (final Area area : areas) {
            area.crowded = false;
            rest += area.cost;
        }
        while (!areas.isEmpty()) {
            final Area first = areas.getFirst();
            final double beside = Math.max(first.cost, rest / threads);
            rest -= first.cost;
            final double next = areas.size() == 1 ? 0.0 : areas.get(1).cost;
            if (!Team.ALWAYS && first.cost < LEAST_CROWDED || !Team.isFor(first)) {
                break;
            }
            if (!Team.ALWAYS) {
                final TeamGain gain = first.gain(threads);
                gain.next(first.cost);
                if (first.cost / gain.expected() + Math.max(next, rest / threads) > 0.95 * beside) {
                    break;
                }
                if (gain.isTrial() && !gain.wantsTeam()) {
                    trial = first;
                    break;
                }
            }
            first.crowded = true;
            crowded.add(first);
            areas.removeFirst();
        }
        return crowded;
    }

    private static void runCrowded(final Area area) {
        final long before = area.cost;
        final long start = Timings.start();
        final long clock = Team.clockNanos;
        final long work = Team.workNanos;
        Timings.startAreas();
        Areas.askInPass(false); // nobody else runs, but in the turns
        try {
            run(Here.now(), area);
        } finally {
            Areas.askInPass(true);
            area.crowded = false;
            Timings.endCrowded(start, Team.workNanos - work - (Team.clockNanos - clock));
        }
        final TeamGain gain = area.gain(Crew.parallelism());
        gain.measured(true, area.cost);
        area.cost = gain.isTrial() && before != 0L ? before : (long)(area.cost * gain.known());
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
        level.getChunkSource().weft$beforeAreas();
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
        map.seed = level.random.nextLong();
        int rows = 0;
        for (int i = 0; i < areas.size(); ++i) {
            final Area area = areas.get(i);
            area.prepare();
            rows += area.table() == null ? 0 : area.table().size();
        }
        map.rows = rows;
        map.nowhere().seed(map.seed); // it does not always run, but somebody can arrive there
        Budgets.give(level, areas, MinecraftServer.currentTick);
        Timings.end(Timings.Phase.AREA_FRONT, prepare);
    }

    /** What happens for the whole level after its areas. */
    private static void end(final ServerLevel level, final BooleanSupplier hasTimeLeft) {
        final AreaMap map = level.weft$areas;
        final Area nowhere = map.nowhere();
        nowhere.cost = 0L;
        if (!nowhere.isIdle()) {
            run(Here.now(), nowhere);
        }
        final long start = Timings.start();
        final List<Area> areas = map.all();
        for (int i = 0; i < areas.size(); ++i) {
            final Area area = areas.get(i);
            level.weft$subTicks(area.subTicks);
            if (area.table() != null) {
                area.table().catchUp(); // what others have left there after its loop. At the next front it can be another area
            }
        }
        Budgets.takeBack(level, areas);
        level.spigotConfig.currentPrimedTnt = 0;
        if (!level.explosionDensityCache.isEmpty()) {
            level.explosionDensityCache.clear();
        }
        level.weft$endHandling();
        Timings.end(Timings.Phase.AREA_END, start);
        level.getChunkSource().weft$unload(hasTimeLeft);
        Lane.over();
    }

    /** The connection of a player ticks with his area, all others when the levels are done. */
    private static void giveToArea(final Connection connection) {
        if (connection.isConnected() && connection.getPacketListener() instanceof final ServerGamePacketListenerImpl listener) {
            final Area area = listener.player.weft$area;
            if (area != null && area.ownsLists() && !listener.player.isRemoved()) {
                final Area now = area.current();
                if (now.ownsLists() && now != now.level.weft$areas.nowhere()) {
                    now.connections.add(connection);
                }
            }
        }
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
        if (entity.weft$lastTurn != MinecraftServer.currentTick || again) {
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
        final Here here = beside ? Here.orNull() : null;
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
                level.weft$subTicks(area.subTicks); // else the next tick gives out the same numbers again
            }
        }
        entities.clear();
    }

    /** While areas run beside the main thread, it must not let the chunk system change them between two of its own turns. */
    public static boolean isBeside() {
        return beside;
    }

    // ---- an area

    /** The ticks of all areas. Everybody takes the next one until none is left. */
    private static final class AreaWork extends Work {

        private final Area[] areas;
        /** Places of areas that call the main thread, the one that calls most first. */
        private final int[] calling;
        /** How many of them the main thread has looked at. The first is its own from the beginning. */
        private int asked;
        private final java.util.concurrent.atomic.AtomicIntegerArray taken;
        private final java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger();
        private final java.util.concurrent.atomic.AtomicInteger done = new java.util.concurrent.atomic.AtomicInteger();
        @Nullable
        private volatile Throwable thrown;
        @Nullable
        private ServerLevel where;

        AreaWork(final Area[] areas) {
            this.areas = areas;
            this.taken = new java.util.concurrent.atomic.AtomicIntegerArray(areas.length);
            this.calling = Crew.parallelism() > 1 && MAINS.on() ? calling(areas) : new int[0];
            if (this.calling.length != 0) {
                this.taken.setPlain(this.calling[0], 1); // before anybody else can
            }
        }

        private static int[] calling(final Area[] areas) {
            if (areas.length == 1) {
                return new int[1];
            }
            return java.util.stream.IntStream.range(0, areas.length).filter(i -> areas[i].lane >= LEAST_LANE).boxed()
                .sorted((a, b) -> Long.compare(areas[b].lane, areas[a].lane)).mapToInt(Integer::intValue).toArray();
        }

        /** Main thread. Returns when all are done. */
        void run() {
            if (Crew.parallelism() == 1 || this.areas.length == 0) {
                this.work();
                return;
            }
            Crew.publish(this, this.areas.length - 1);
            try {
                this.work();
            } catch (final Throwable thrown) {
                this.failed(null, thrown);
            }
            final long start = Timings.start();
            do { // whatever happens here, nobody may go on while an area runs: after an exception everything is saved
                try {
                    Lane.serveUntil(this::isDone);
                } catch (final Throwable thrown) {
                    this.failed(null, thrown);
                }
            } while (!this.isDone());
            Timings.end(Timings.Phase.PARALLEL_WAIT, start);
            Crew.withdraw();
        }

        private synchronized void failed(@Nullable final Area area, final Throwable thrown) {
            if (this.thrown == null) {
                this.where = area == null ? MinecraftServer.getServer().overworld() : area.level;
                this.thrown = thrown;
            } else {
                LOGGER.error("One more exception, in {}", area, thrown);
            }
        }

        boolean isDone() {
            return this.done.get() == this.areas.length;
        }

        @Override
        protected void work() {
            final Here here = Here.now();
            if (here.ofAreaThread && this.next.get() >= this.areas.length) {
                return;
            }
            while (!here.ofAreaThread || Crew.mayGoOn((AreaThread)here.thread)) {
                if (!here.ofAreaThread) {
                    Lane.serve();
                }
                final int index = here.ofAreaThread ? this.take() : this.takeForMain();
                if (index < 0) {
                    return;
                }
                final Area area = this.areas[index];
                try {
                    AreaRun.run(here, area);
                } catch (final Throwable thrown) {
                    this.failed(area, thrown);
                } finally {
                    if (this.done.incrementAndGet() == this.areas.length) {
                        Lane.wakeMain();
                    }
                }
            }
        }

        /** The dearest that is left, or -1. */
        private int take() {
            for (int index; (index = this.next.getAndIncrement()) < this.areas.length; ) {
                if (this.taken.compareAndSet(index, 0, 1)) {
                    return index;
                }
            }
            return -1;
        }

        private int takeForMain() {
            if (this.asked == 0 && this.calling.length != 0) {
                return this.calling[this.asked++];
            }
            while (this.asked < this.calling.length) {
                final int index = this.calling[this.asked++];
                if (this.taken.compareAndSet(index, 0, 1)) {
                    return index;
                }
            }
            return this.take();
        }

        void rethrow() {
            if (this.thrown != null) {
                throw crash(this.where, this.thrown);
            }
        }

        long nanos() {
            long sum = 0L;
            for (final Area area : this.areas) {
                sum += area.cost;
            }
            return sum;
        }

        long longest() {
            long most = 0L;
            for (final Area area : this.areas) {
                most = Math.max(most, area.cost);
            }
            return most;
        }
    }

    /** The whole tick of an area of a divided level. Whoever calls this runs it; whatever happens, it is at rest afterwards. */
    private static void run(final Here here, final Area area) {
        final long start = System.nanoTime();
        final long waited = here.waited;
        final AreaMap map = area.level.weft$areas;
        here.enter(area);
        final TurnState state = Shared.isShared() ? TurnState.now() : null;
        if (state != null) {
            state.area = area.areaState();
        }
        area.handlingTick = true;
        area.step = Area.BEFORE_ENTITIES;
        area.seed(map.seed);
        try {
            if (map.runsNormally && !area.level.isDebug()) {
                area.beginWork(here);
                area.scheduledTicks.run(here, () -> scheduledTicks(Here.now(), area)); // the main thread can do such a part, see Phase
            }
            area.beginWork(here);
            final long loader = Timings.start();
            area.level.moonrise$getPlayerChunkLoader().weft$tick(area.players());
            Timings.end(Timings.Phase.CHUNK_LOADER, loader);
            area.chunkTicks.run(here, () -> areaChunks(Here.now(), area));
            here.turn.end();
            final long tracker = Timings.start();
            area.level.getChunkSource().chunkMap.weft$track(here, area);
            Timings.end(Timings.Phase.TRACKER, tracker);
            if (map.runsNormally) {
                area.beginWork(here);
                area.blockEventTicks.run(here, () -> blockEvents(Here.now(), area));
            }
            here.turn.end();
            area.handlingTick = false;
            area.step = Area.ENTITIES;
            if (map.isAwake) {
                entities(here, area);
                area.beginWork(here);
                area.blockEntityTicks.run(here, () -> blockEntities(Here.now(), area));
                here.turn.end();
            }
            if (!area.connections.isEmpty()) {
                area.step = Area.CONNECTIONS;
                connections(here, area);
            }
            save(area);
        } finally {
            here.turn.end();
            area.handlingTick = false;
            area.connections.clear();
            if (state != null) {
                state.area = null;
            }
            here.leave();
            if (!here.ofAreaThread) {
                Lane.over();
            }
            area.cost = System.nanoTime() - start;
            area.lane = here.ofAreaThread ? here.waited - waited : area.lane - (area.lane >> 6);
        }
    }

    private static void areaChunks(final Here here, final Area area) {
        long start = Timings.start();
        area.level.getChunkSource().weft$tickArea(here, area);
        Timings.end(Timings.Phase.CHUNK_LOOP, start);
        start = Timings.start();
        area.level.getChunkSource().weft$broadcast(area);
        Timings.end(Timings.Phase.BROADCAST, start);
    }

    /** The second half of the players, as in {@code ServerConnectionListener.tick}, and what is sent to them at the end of the tick. */
    private static void connections(final Here here, final Area area) {
        final long start = Timings.start();
        final long seed = connectionSeed(area);
        if (area.crowded) {
            PlayerTurns.run(here, area);
        }
        for (final Connection connection : area.connections) {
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
                MinecraftServer.getServer().getConnection().weft$tick(connection);
                listener.chunkSender.sendNextChunks(player);
                if (!listener.weft$resumesWithTape()) { // else he is flushed with all others when the tick is over
                    listener.resumeFlushing();
                }
            } finally {
                here.turn.end();
            }
        }
        Timings.end(Timings.Phase.CONNECTIONS, start);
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
        level.getChunkSource().weft$beforeAreas(); // main, beside
        Lane.over();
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
        if (area.ownsLists() && !area.crowded || !Team.run(here, area)) {
            Turns.forEach(area.level, area.entities(), area.level::weft$turn);
        }
        Timings.end(Timings.Phase.ENTITIES, start);
    }

    private static void blockEntities(final Here here, final Area area) {
        final long start = Timings.start();
        area.level.weft$tickBlockEntities(area);
        Timings.end(Timings.Phase.BLOCK_ENTITIES, start);
    }
}
