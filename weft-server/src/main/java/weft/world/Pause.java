package weft.world;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import weft.Switch;
import weft.Timings;
import weft.area.Area;

/**
 * Work that has to be done now and then, but not in the tick: a server that keeps up waits after each tick for the next one. If there
 * is no pause, the next tick does its share itself. So the same things happen as often as before.
 */
public final class Pause {

    /** The regular looks at chunks that a plugin may have changed without telling anyone, and what the next spawn attempts need to know. */
    static final Switch SWITCH = Switch.of("pausework", true);

    private static final long NANOS = 1_000_000L; // of one pause
    private static final long MARGIN = 5_000_000L; // before the next tick

    private Pause() {
    }

    /** Between two ticks, on the main thread. */
    public static void use(final MinecraftServer server) {
        final long time = Timings.start();
        final long until = Math.min(System.nanoTime() + NANOS, server.weft$nextTickTime() - MARGIN);
        for (final ServerLevel level : server.getAllLevels()) {
            if (level.weft$tickTable == null || System.nanoTime() >= until) {
                continue;
            }
            if (SWITCH.on()) {
                if (level.weft$areas.isDivided()) {
                    for (final Area area : level.weft$areas.all()) {
                        area.spawnLoop().prepare(area.table(), until);
                        area.table().checkAhead();
                    }
                } else {
                    level.getChunkSource().weft$prepareSpawns(until);
                    level.weft$tickTable.checkAhead();
                }
            }
            if (!LiveTicks.SWITCH.enabled()) {
                continue;
            }
            for (final Area area : level.weft$areas.all()) {
                while (System.nanoTime() < until && area.table().findLive()) {
                    // the next chunk
                }
            }
        }
        Timings.endPause(time);
    }
}
