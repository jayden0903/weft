package weft.area;

import java.util.function.BooleanSupplier;
import net.minecraft.server.level.ServerLevel;
import weft.Timings;
import weft.lane.Lane;
import weft.turn.Turns;

/**
 * The tick of a level, cut into what the main thread does for the level and what belongs to an area. {@link #level} runs all steps in the order of {@code
 * ServerLevel.tick}, which is Paper's loop and stays next to it for {@code weft.areas=false}: whoever changes the one has to look at the other.
 *
 * <p>For now a level is one area, and the main thread runs it between its own steps. The steps are methods of their own so that they can be put together
 * in the order of {@code areas.md} 1.3: what is marked <b>main</b> at the front of the tick or beside the areas, what is marked <b>area</b> in one go for each
 * area, on any thread. The second half of the players and sending come after all levels as in Paper ({@code MinecraftServer.tickChildren}).</p>
 */
public final class AreaRun {

    private AreaRun() {
    }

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
            weft.team.Team.soon(area);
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
        area.level.weft$runBlockEvents(area);
        Timings.end(Timings.Phase.BLOCK_EVENTS, start);
    }

    private static void entities(final Here here, final Area area) {
        final long start = Timings.start();
        if (!weft.team.Team.run(here, area)) {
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
