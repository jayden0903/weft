package weft.lane;

import weft.area.Here;

/**
 * A part of the tick of an area in which one event can follow the other: scheduled ticks with a listener for block physics or flowing water, hoppers with one for moved items. Each call costs the
 * main thread more than the short piece of server code between two of them. If that is so, the main thread does the whole part, and the area waits once.
 *
 * <p>Whether it is so is measured: how many calls the part made on an area thread, and how long it took without them. Only calls that somebody hears count, so without such a plugin it always runs on
 * the area thread. Belongs to whoever runs the area.</p>
 */
public final class Phase {

    /** What a call costs the main thread: it has to notice it, to bring what the caller had in its caches, and to answer. */
    private static final long CALL_NANOS = Long.getLong("weft.lane.callNanos", 2_500L);
    /** So often on the main thread, then it is measured again. */
    private static final int TIMES = 63;

    private int left;
    private int heard;

    public void run(final Here here, final Runnable work) {
        if (!here.ofAreaThread) {
            work.run();
            return;
        }
        if (this.left > 0) {
            --this.left;
            LaneStats.phase();
            Lane.call(here, () -> {
                final int before = Lane.heard();
                work.run();
                this.heard = Lane.heard() - before;
            });
            if (this.heard == 0) {
                this.left = Math.min(this.left, 3); // it may be over
            }
            return;
        }
        final long calls = here.calls;
        final long waited = here.waited;
        final long start = System.nanoTime();
        work.run();
        final long made = here.calls - calls;
        if (made > 1 && made * CALL_NANOS > System.nanoTime() - start - (here.waited - waited)) {
            this.left = TIMES;
        }
    }
}
