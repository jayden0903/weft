package weft.turn;

import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.pathfinder.PathTypeCache;
import weft.area.AreaThread;
import weft.area.Areas;
import weft.area.Crew;

/** The path type cache of a level is written when it is read, so every {@link AreaThread} has one of its own. The main thread has Paper's. */
public final class WorkerPathTypes {

    private final PathTypeCache[] caches = new PathTypeCache[Math.max(0, Crew.THREADS) + Crew.SPARES];

    @Nullable
    public static WorkerPathTypes create() {
        return Areas.ENABLED ? new WorkerPathTypes() : null;
    }

    /** Only on an area thread. */
    public PathTypeCache ofThisThread() {
        final int index = ((AreaThread)Thread.currentThread()).index;
        final PathTypeCache cache = this.caches[index];
        return cache != null ? cache : (this.caches[index] = new PathTypeCache());
    }

    /** A block was written. A thread that ticks another area at this time never asked for a position there, and what it finds in its own place it may lose. */
    public void invalidate(final BlockPos pos) {
        for (final PathTypeCache cache : this.caches) {
            if (cache != null) {
                cache.invalidate(pos);
            }
        }
    }
}
