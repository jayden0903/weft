package weft.net;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.entity.Entity;
import weft.Switch;
import weft.Weft;

/** Asks for every entity whether the tracker can pass over it in this tick, see {@link IdleTracking}. One per level, main thread only. */
public final class IdleScan {

    private static final Switch TOUCH = Switch.of("tracktouch", true);
    private static final int BLOCK = 64;

    private final IdleTracking[] trackers = new IdleTracking[BLOCK];
    private final ChunkAudience.Range[] ranges = new ChunkAudience.Range[BLOCK];
    /** Only written, so that the reads of {@link #touch} are not optimized away. */
    public int touched;
    private Entity[] entities;
    private int size;
    private ViewTracker view;
    private boolean touch;

    /** Before the tracker looks at the first entity. */
    public void start(final Entity[] entities, final int size, final ViewTracker view) {
        this.entities = entities;
        this.size = size;
        this.view = view;
        this.touch = TOUCH.on();
    }

    /** Whether the tracker has nothing to do for the entity whose turn it is. */
    public boolean isIdle(final ChunkMap.TrackedEntity tracker, final Entity entity) {
        final int result = tracker.weft$skip(entity, this.view);
        if (result == IdleTracking.BUSY) {
            return false;
        }
        if (Weft.VERIFY) {
            tracker.weft$verify(entity, result);
        }
        return true;
    }

    /**
     * Before the turn of the entity at this place: reads one field of every cache line that {@link IdleTracking#weft$skip}
     * is going to need for it and the next ones. Nearly none of them are in the cache any more. Here no read has to wait for
     * the result of another one, so the processor loads many at once.
     */
    public void prepare(final int index) {
        if ((index & (BLOCK - 1)) == 0 && this.touch) {
            this.touched = this.touch(index, Math.min(index + BLOCK, this.size));
        }
    }

    /** The same for a piece of the list, not longer than a block. */
    void prepare(final int from, final int to) {
        if (this.touch) {
            this.touched = this.touch(from, to);
        }
    }

    /** The same between two ticks, for up to {@value BLOCK} entities. */
    public void warmUp(final Entity[] entities, final int from, final int to) {
        if (IdleTracking.SWITCH.on()) {
            this.entities = entities;
            this.touched = this.touch(from, to);
            this.entities = null;
        }
    }

    private int touch(final int from, final int to) {
        int sum = 0;
        for (int i = from; i < to; ++i) {
            final Entity entity = this.entities[i];
            if (entity != null) { // the list may have become shorter
                sum += entity.weft$moves + (entity.hasImpulse ? 1 : 0);
                this.trackers[i - from] = entity.moonrise$getTrackedEntity();
            }
        }
        int ranges = 0;
        for (int i = 0; i < to - from; ++i) {
            final IdleTracking tracker = this.trackers[i];
            if (tracker != null) {
                sum += tracker.weft$touch();
                this.trackers[i] = null;
                if (tracker.weft$range != null) {
                    this.ranges[ranges++] = tracker.weft$range;
                }
            }
        }
        for (int i = 0; i < ranges; ++i) {
            sum += this.ranges[i].touch();
        }
        for (int i = 0; i < ranges; ++i) {
            sum += this.ranges[i].owner.touch();
            this.ranges[i] = null;
        }
        return sum;
    }

    /** The tracker is done. */
    public void finish() {
        this.entities = null;
        this.view = null; // it knows the players of this moment
    }
}
