package weft.lane;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import weft.area.Area;
import weft.area.AreaThread;
import weft.area.Areas;
import weft.area.Crew;
import weft.area.Here;
import weft.area.Work;
import weft.state.AreaState;
import weft.state.Shared;
import weft.state.TurnState;
import weft.turn.Turns;

/**
 * Only to try the lane in a real server before a level can be more than one area: with {@code -Dweft.lane.levels=true} every level is an area, and all levels tick at the same time. What the main thread
 * does for them comes first, then the areas run from their scheduled ticks to their block entities, on the area threads and on the main thread. With {@code weft.threads=0} the same happens one after
 * the other.
 */
public final class LevelsAtOnce {

    public static final boolean ON = Areas.ENABLED && Shared.SWITCH.enabled() && Boolean.getBoolean("weft.lane.levels");
    /** In every how many ticks the main thread takes levels as well. */
    private static final int MAIN = 3;
    /** Every how many ticks the counters of the lane go to the log, 0 for never. */
    private static final int REPORT = Integer.getInteger("weft.lane.report", 0);

    /** What each level has given out: the ids that a turn gives must not depend on what other levels do meanwhile. Replaced, not changed. */
    private static volatile Map<AreaState, int[]> ids = Map.of();

    private LevelsAtOnce() {
    }

    public static int nextEntityId(final AtomicInteger shared) {
        final AreaState area = TurnState.now().area;
        final int[] last = area == null ? null : ids.get(area);
        return last == null ? shared.incrementAndGet() : ++last[0];
    }

    /** The loop over the levels in {@code MinecraftServer.tickChildren}. Main thread. */
    public static void tick(final MinecraftServer server, final BooleanSupplier hasTimeLeft) {
        final List<ServerLevel> levels = new ArrayList<>();
        for (final ServerLevel level : server.getAllLevels()) {
            levels.add(level);
            level.hasPhysicsEvent = org.bukkit.event.block.BlockPhysicsEvent.getHandlerList().getRegisteredListeners().length > 0;
            level.hasEntityMoveEvent = io.papermc.paper.event.entity.EntityMoveEvent.getHandlerList().getRegisteredListeners().length > 0;
            level.updateLagCompensationTick();
            level.weft$skipHopperEvents = level.paperConfig().hopper.disableMoveEvent || org.bukkit.event.inventory.InventoryMoveItemEvent.getHandlerList().getRegisteredListeners().length == 0;
            if (level.weft$areaAt == null) {
                final AreaState whole = new AreaState(level);
                level.weft$areaStates.add(whole);
                level.weft$areaAt = (chunkX, chunkZ) -> whole;
                final Map<AreaState, int[]> all = new IdentityHashMap<>(ids);
                all.put(whole, new int[] {100_000_000 + 50_000_000 * all.size()});
                ids = all;
            }
        }
        PluginTurns.tick(server.getTickCount());
        if (REPORT > 0 && server.getTickCount() % REPORT == 0) {
            LaneStats.describe().forEach(line -> MinecraftServer.LOGGER.info("[weft-lane] {}", line));
        }
        Turns.useOwnRandom(true);
        final List<ServerLevel> awake = new ArrayList<>();
        for (final ServerLevel level : levels) {
            level.weft$areas.front();
            level.weft$front();
            if (level.tickRateManager().runsNormally()) {
                level.weft$tickRaids();
            }
            level.getChunkSource().weft$beforeAreas();
            if (level.weft$isAwake()) {
                awake.add(level);
                if (level.getDragonFight() != null && level.tickRateManager().runsNormally()) {
                    level.getDragonFight().tick();
                }
                io.papermc.paper.entity.activation.ActivationRange.activateEntities(level);
                level.weft$beforeEntities();
            }
        }
        Lane.over();
        Shared.begin(levels);
        final List<ServerLevel> order = new ArrayList<>(levels);
        order.sort(Comparator.comparingLong(level -> -level.weft$areas.all().getFirst().cost));
        final AtomicInteger next = new AtomicInteger();
        final AtomicInteger left = new AtomicInteger(order.size());
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        final int threads = Crew.parallelism() - 1;
        if (threads != 0) {
            Crew.publish(new Work() {
                @Override
                protected void work() {
                    while (Crew.mayGoOn((AreaThread)Thread.currentThread())) {
                        final int index = next.getAndIncrement();
                        if (index >= order.size()) {
                            break;
                        }
                        run(order.get(index), awake, thrown);
                        if (left.decrementAndGet() == 0) {
                            Lane.wakeMain();
                        }
                    }
                }
            }, threads);
        }
        try {
            for (int index; (threads == 0 || server.getTickCount() % MAIN == 0) && (index = next.getAndIncrement()) < order.size(); ) {
                run(order.get(index), awake, thrown);
                left.decrementAndGet();
                Lane.over();
            }
            Lane.serveUntil(() -> left.get() == 0);
        } finally {
            if (threads != 0) {
                Crew.withdraw();
            }
            Shared.end();
        }
        if (thrown.get() != null) {
            throw new IllegalStateException("Exception ticking a level", thrown.get());
        }
        for (final ServerLevel level : levels) {
            level.getChunkSource().weft$unload(hasTimeLeft);
            if (!level.explosionDensityCache.isEmpty()) {
                level.explosionDensityCache.clear();
            }
        }
        Lane.over();
    }

    /** One level from its scheduled ticks to its block entities. */
    private static void run(final ServerLevel level, final List<ServerLevel> awake, final AtomicReference<Throwable> thrown) {
        final Here here = Here.now();
        final Area area = level.weft$areas.all().getFirst();
        final long start = System.nanoTime();
        final TurnState state = ((TickThread)Thread.currentThread()).weft$turnState;
        final boolean runsNormally = level.tickRateManager().runsNormally();
        final long seed = level.random.nextLong(); // before there is a turn: the level's own numbers
        here.enter(area);
        state.area = level.weft$areaStates.getFirst();
        try {
            here.turn.beginWork(seed, 1);
            if (runsNormally && !level.isDebug()) {
                area.scheduledTicks.run(here, () -> level.weft$runScheduledTicks(area));
            }
            Lane.between(here);
            area.chunkTicks.run(here, () -> level.getChunkSource().weft$tickChunks(area));
            Lane.between(here);
            level.getChunkSource().weft$track(area);
            Lane.between(here);
            if (runsNormally) {
                area.blockEventTicks.run(here, () -> level.weft$runBlockEvents(area));
            }
            level.weft$endHandling();
            here.turn.end();
            if (awake.contains(level)) {
                Turns.forEach(level, area.entities(), level::weft$turn);
                Lane.between(here);
                here.turn.beginWork(seed, 2);
                area.blockEntityTicks.run(here, () -> level.weft$tickBlockEntities(area));
            }
        } catch (final Throwable failure) {
            thrown.compareAndSet(null, failure);
        } finally {
            here.turn.end();
            state.area = null;
            here.leave();
            area.cost = System.nanoTime() - start;
        }
    }
}
