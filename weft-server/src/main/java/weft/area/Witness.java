package weft.area;

import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

/**
 * With {@link Areas#VERIFY}: says so when a thread ticks or writes something whose area it does not have, wherever the server asks whether this is a tick thread, and at a few places more.
 * A {@link Gate} stands where somebody has thought of another area, this one also where nobody has. It only looks and never waits, so it changes nothing.
 *
 * <p>A thread has the area that it runs, the main thread also those that rest for its lane turn, and a turn those it has borrowed. While a {@link weft.team.Team} runs, all other areas are
 * at rest and it looks after its own itself.</p>
 */
public final class Witness {

    /** Off: only with {@link Areas#VERIFY}. */
    private static final weft.Switch SWITCH = weft.Switch.of("areas.watch", true);
    /** Whether somebody looks at all. For the area threads it costs one look into a table where the server asks for the thread anyway, and what it finds sends the server back to {@link OneThread}. */
    public static final boolean LOOKS = Areas.VERIFY || SWITCH.enabled() && Areas.ENABLED;

    private Witness() {
    }

    private static boolean looks() {
        return Areas.isRunning() && (Areas.VERIFY || SWITCH.on() && Here.onAreaThread());
    }

    public static void entity(final Entity entity, final String what) {
        if (looks() && entity.valid) { // before it is in a level it is whoever's who makes it
            area(entity.weft$area, what, entity);
        }
    }

    public static void place(@Nullable final Level level, final BlockPos pos, final String what) {
        place(level, pos.getX() >> 4, pos.getZ() >> 4, what);
    }

    public static void place(@Nullable final Level level, final int chunkX, final int chunkZ, final String what) {
        if (!looks() || what.equals("Cannot move entity off-main") && Here.onAreaThread()) {
            return; // a guest until the tick is over. The lists of the chunk have a lock and a version for that
        }
        if (level instanceof final ServerLevel server) {
            area(server.weft$areas.at(chunkX, chunkZ), what, null);
        }
    }

    /** The lists of an area are about to change. Those of an undivided level are not in use while its parts run. */
    public static void lists(@Nullable final Area area, final String what) {
        if (Areas.isRunning() && area != null && area.ownsLists()) {
            area(area, what, null);
        }
    }

    /** A thread that enters an area writes that it runs, and only then sees that the area is wanted and goes back. For that moment it looks as if nobody had waited. */
    private static boolean holds(@Nullable final Area wanted) {
        final long start = System.nanoTime();
        while (!Here.holds(wanted)) {
            if (!wanted.current().isWanted() || System.nanoTime() - start > 20_000_000L) {
                return false;
            }
            Thread.onSpinWait();
        }
        return true;
    }

    private static void area(@Nullable final Area wanted, final String what, @Nullable final Entity entity) {
        final Here here = Here.orNull();
        if (here == null || !here.isTicking() || holds(wanted)) {
            return;
        }
        if (wanted.current().level.weft$areas.lastFront != net.minecraft.server.MinecraftServer.currentTick) {
            return; // a level that was made in this tick: nobody runs it yet
        }
        if (!wanted.current().level.weft$areas.all().contains(wanted.current())) {
            return; // land that came in this tick, where nobody has been: it runs from the next one on
        }
        Areas.report("not at rest: " + what + (entity == null ? "" : ", " + entity.getType()) + " of " + wanted.current() + (here.ofAreaThread ? ", by an area thread in " + here.area : here.area == null ? ", by the server thread" : ", by the server thread in " + here.area));
    }
}
