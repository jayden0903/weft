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
            this.heard = HandOver.part(here, work);
            if (this.heard == 0) {
                this.left = Math.min(this.left, 3); // it may be over
            }
            return;
        }
        final long calls = here.calls;
        final long waited = here.waited;
        final long served = here.served;
        final long start = System.nanoTime();
        work.run();
        final long made = here.calls - calls;
        final long stood = here.waited - waited;
        if (made > 1 && Math.max(made * HandOver.price(), stood - (here.served - served)) > System.nanoTime() - start - stood) {
            this.left = TIMES;
        }
    }
}
