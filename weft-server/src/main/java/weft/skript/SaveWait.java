package weft.skript;

import java.util.concurrent.locks.LockSupport;

/**
 * How the thread that saves variables waits. Waking it costs the server thread 0.8 us and more. Changes come in runs, and it is
 * asleep again before the next one, so after a change it looks again by itself: at once for a moment, then every two
 * milliseconds until nothing has changed for a second. Nobody has to wake it on a server with players.
 */
public final class SaveWait {

    private static final long LOOK_AGAIN = 100_000L;
    private static final long MOMENT = 1_000_000L;
    private static final long LOOK_LATER = 2_000_000L;
    private static final long STAY_AWAKE = 1_000_000_000L;

    private SaveWait() {
    }

    /** @return true after a short pause, false if the last change is so long ago that it is time to sleep */
    public static boolean pause(final long lastChange) {
        final long since = System.nanoTime() - lastChange;
        if (since >= STAY_AWAKE) {
            return false;
        }
        LockSupport.parkNanos(since < MOMENT ? LOOK_AGAIN : LOOK_LATER);
        // an interrupt only says that the loop has to look whether it is closed
        Thread.interrupted();
        return true;
    }
}
