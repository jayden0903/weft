package weft.kinds;

import ca.spottedleaf.moonrise.common.util.TickThread;
import weft.Verify;

/**
 * A thread that does one kind of work ahead of the tick. The server's own checks let it write what its work belongs to, so it is a tick thread. But it is not the server thread: see {@link weft.area.Here#onServerThread}. It never
 * changes the status of a chunk, sends a packet or calls an event.
 */
public final class KindThread extends TickThread {

    public KindThread(final Runnable run, final String name) {
        super(run, name);
        this.setDaemon(true);
    }

    public static boolean isHere() {
        return Thread.currentThread() instanceof KindThread;
    }

    /** Verify mode, where only the server thread or that of an area may come. */
    public static void verifyNotHere(final String what) {
        Verify.check("kinds.land.thread", !isHere(), () -> what + " by " + Thread.currentThread().getName());
    }
}
