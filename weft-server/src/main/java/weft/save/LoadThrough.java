package weft.save;

import ca.spottedleaf.concurrentutil.executor.PrioritisedExecutor;
import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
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

    /** The other two files of a chunk: the places of interest and the entities. */
    private static final Switch SMALL = Switch.of("loads.small", true);

    /** Set while the thread hands over the tags at the end of a task, so without any lock. */
    private static final ThreadLocal<Boolean> READY = new ThreadLocal<>();

    private LoadThrough() {
    }

    /**
     * Whether the thread that reads the files also makes something of what it has read, instead of a loading thread. In Paper even the news that there is nothing in the file waits until one of
     * those has finished the chunk it is at. The server thread waits for that when a villager looks for a bed near the edge of the loaded land, and he looks at 49 chunks one after the other: up to
     * three seconds while many players join.
     *
     * @param waited whether somebody stands still until it is there. If not, only an empty one stays here
     */
    public static boolean staysWithReader(final MoonriseRegionFileIO.RegionFileType type, final boolean empty, final boolean waited) {
        return (empty || waited) && type != MoonriseRegionFileIO.RegionFileType.CHUNK_DATA && SMALL.on();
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
