package weft.area;

import ca.spottedleaf.moonrise.common.util.TickThread;
import weft.engine.LoopState;

/**
 * A thread of the {@link Crew}. While it has an {@link Here#area area} it is a tick thread for all checks of the server, like the main thread. Without
 * one it helps with parallel loops, and is deliberately none: a loop that tries to move an entity or to call an event fails loudly
 * instead of corrupting data. Plugins never run on it, see {@link weft.lane.Lane}.
 *
 * <p>Ask {@code Thread.currentThread() instanceof AreaThread} only where the point is that this is not the server thread. Whether something may be written
 * is a question for {@link TickThread#isTickThread()} or a {@link Gate}.</p>
 */
public final class AreaThread extends TickThread {

    public final int index;
    /** For the loops of {@link weft.engine.AheadLoop}. */
    public final LoopState loop = new LoopState();
    volatile boolean parked;
    /** In {@link Crew#doze}. */
    volatile boolean dozes;
    /** The {@link Work#id} of the last work that it has been in. */
    int seen;
    /** The newest {@link Crew#beside} that it has been in. It goes back to any of them when there is a piece. */
    int seenBeside;

    AreaThread(final int index) {
        super("Weft Area Thread #" + index);
        this.index = index;
        this.setDaemon(true);
        this.setPriority(Thread.NORM_PRIORITY + 2); // like the server thread: the main thread waits for the slowest one
    }

    @Override
    public void run() {
        weft.Counts.preferFastCores();
        Crew.run(this);
    }
}
