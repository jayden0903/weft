package weft.world;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.chunk_system.util.ParallelSearchRadiusIteration;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.level.ChunkTrackingView;
import weft.Switch;

/**
 * A player walks into the next chunk. Paper then looks at every chunk around him, 529 with a view distance of 10, twice in a hash table each. If he had all of his chunks before that step, only those at
 * the edges can need something: they are new, or they are now near enough to tick, or they begin or stop being shown. This says which ones these are, in the order in which Paper comes to them.
 */
public final class LoaderSteps {

    public static final Switch SWITCH = Switch.of("chunkloader.steps", true);
    /** By distances and direction. A server has a handful. */
    private static final ConcurrentHashMap<Long, long[]> TABLES = new ConcurrentHashMap<>();

    private LoaderSteps() {
    }

    /** Whether it is a step into one of the eight chunks around, or none. */
    public static boolean isStep(final int dx, final int dz) {
        return dx >= -1 && dx <= 1 && dz >= -1 && dz <= 1;
    }

    /**
     * @param dx where he went, -1 to 1
     * @return places relative to the chunk where he is now, see {@link CoordinateUtils#getChunkKey(int, int)}
     */
    public static long[] of(final int load, final int send, final int tick, final int dx, final int dz) {
        final long key = (long)load << 24 | (long)send << 16 | (long)tick << 8 | (dx + 1) * 3L + dz + 1L;
        final long[] known = TABLES.get(key);
        return known != null ? known : TABLES.computeIfAbsent(key, unused -> make(load, send, tick, dx, dz));
    }

    static long[] make(final int load, final int send, final int tick, final int dx, final int dz) {
        final LongArrayList places = new LongArrayList();
        for (final long place : ParallelSearchRadiusIteration.getSearchIteration(load + 1)) {
            final int x = CoordinateUtils.getChunkX(place);
            final int z = CoordinateUtils.getChunkZ(place);
            final boolean had = distance(x + dx, z + dz) <= load + 1;
            final boolean ticks = distance(x, z) <= tick && distance(x + dx, z + dz) > tick;
            if (!had || ticks || isShown(x, z, send) != isShown(x + dx, z + dz, send)) {
                places.add(place);
            }
        }
        return places.toLongArray();
    }

    private static int distance(final int x, final int z) {
        return Math.max(Math.abs(x), Math.abs(z));
    }

    /** As in {@code PlayerChunkLoaderData.update}. */
    static boolean isShown(final int x, final int z, final int send) {
        return distance(x, z) <= send + 1 && ChunkTrackingView.isWithinDistance(0, 0, send, x, z, true);
    }
}
