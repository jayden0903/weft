package weft.world;

import ca.spottedleaf.moonrise.common.list.IteratorSafeOrderedReferenceSet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import weft.Switch;
import weft.entity.EntityAhead;

/**
 * Right before a tick, in the time in which the server has nothing to do: reads what the tick is going to read from the entities.
 *
 * <p>Between two ticks of a server that keeps up lie tens of milliseconds, in which other programs and the server's own threads fill the caches. Without this
 * the tick starts with cold ones and waits for the memory at every other step. The values are not used, and nothing is
 * changed. Packets and tasks go first, they are looked for after every few entities. A server that needs its whole tick has no such time and does nothing here.
 * It costs processor time between the ticks, so it only runs in time that {@code weft.awake} would spend on waiting.</p>
 */
public final class Warmup {

    static final Switch SWITCH = Switch.of("warmup", true);

    private static final int STEP = 64;
    private static final long LONGEST = 5_000_000L;
    private static final long SPARE = 300_000L;

    /** How long all of it takes, from the last times. */
    private static long needed = 2_000_000L;
    private static long spent;
    private static int level;
    private static int position;
    private static boolean done = true;

    private Warmup() {
    }

    /**
     * Main thread: a tick is over, and the next one starts at this time.
     *
     * @param awake how long before that the thread stops sleeping, whatever happens here
     */
    public static void tickEnded(final long now, final long nextTick, final long awake) {
        if (!done) { // the time was too short
            needed = Math.min(needed + needed / 4L, LONGEST);
        }
        spent = 0L;
        done = !SWITCH.on() || nextTick - now < 2L * needed + SPARE || planned() > awake;
        level = 0;
        position = 0;
    }

    /** So long before the next tick {@link #step} should be called again and again, 0 for not at all. */
    public static long lead() {
        return done ? 0L : planned();
    }

    private static long planned() {
        return Math.max(Math.min(needed + needed / 4L, LONGEST) - spent, 0L) + SPARE;
    }

    /** Reads for the next few entities. */
    public static void step(final MinecraftServer server) {
        final long start = System.nanoTime();
        int index = 0;
        ServerLevel current = null;
        for (final ServerLevel level : server.getAllLevels()) {
            if (index++ == Warmup.level) {
                current = level;
                break;
            }
        }
        if (current == null) {
            done = true;
            needed = Math.max(100_000L, needed + (spent - needed) / 8L);
            return;
        }
        final IteratorSafeOrderedReferenceSet<Entity> entities = current.weft$entityTickList().weft$entities();
        final int size = entities.weft$listSize();
        final int tracked = current.getChunkSource().chunkMap.weft$tracked();
        if (position >= Math.max(size, tracked) || current.weft$areas.isDivided() && weft.area.AreaRun.isShared()) { // then areas run on other threads, with caches of their own
            ++Warmup.level;
            position = 0;
            return;
        }
        final int end = position + STEP;
        if (position < tracked) {
            current.getChunkSource().chunkMap.weft$warmUp(position, Math.min(end, tracked));
        }
        if (position < size) {
            EntityAhead.readBatch(entities, position, Math.min(end, size));
        }
        position = end;
        spent += System.nanoTime() - start;
    }
}
