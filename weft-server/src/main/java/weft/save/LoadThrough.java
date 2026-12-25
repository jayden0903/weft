package weft.save;

import ca.spottedleaf.concurrentutil.executor.PrioritisedExecutor;
import weft.Switch;

/**
 * Loading a chunk takes two steps beside the server thread: the bytes of the file become tags, the tags become a chunk. In Paper the second one is a task of its own and waits in a queue behind the first ones
 * of all other chunks, and it gets a copy of the tags, while the reader keeps the original until the whole load is over. When many players join, the tags of thousands of chunks are alive at the same time
 * (100 to 200 kB each, twice), they get old, and with a small heap whole collections stop the server for a second.
 *
 * <p>Here the thread that has read the tags goes on with the same chunk at once, and the last one who waits for the tags gets the original, once nobody else can find it.</p>
 */
public final class LoadThrough {

    public static final Switch SWITCH = Switch.of("loads.through", true);

    /** Set while the thread hands over the tags at the end of a task, so without any lock. */
    private static final ThreadLocal<Boolean> READY = new ThreadLocal<>();

    private LoadThrough() {
    }

    public static void hand(final Runnable over) {
        READY.set(Boolean.TRUE);
        try {
            over.run();
        } finally {
            READY.remove();
        }
    }

    /** The second step: now, or in Paper's queue. */
    public static void next(final PrioritisedExecutor.PrioritisedTask task) {
        if (READY.get() != null) {
            READY.remove(); // only for this step, not for what it starts itself
            task.execute();
        } else {
            task.queue();
        }
    }
}
