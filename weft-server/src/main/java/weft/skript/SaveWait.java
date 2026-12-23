package weft.skript;

import java.util.concurrent.locks.LockSupport;

/**
 * How the thread that saves variables waits. Waking it costs the server thread 0.8 us. Changes come in runs, and it is
 * asleep again before the next one, so after a change it stays awake for a moment and looks again.
 */
public final class SaveWait {

    private static final long LOOK_AGAIN = 100_000L;
    private static final long STAY_AWAKE = 1_000_000L;

    private SaveWait() {
    }

    /** @return true after a short pause, false if the last change is so long ago that it is time to sleep */
    public static boolean pause(final long lastChange) {
        if (System.nanoTime() - lastChange >= STAY_AWAKE) {
            return false;
        }
        LockSupport.parkNanos(LOOK_AGAIN);
        // an interrupt only says that the loop has to look whether it is closed
        Thread.interrupted();
        return true;
    }
}
