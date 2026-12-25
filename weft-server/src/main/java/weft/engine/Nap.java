package weft.engine;

import java.util.Locale;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import weft.Switch;

/**
 * Short waits. Java on Windows cannot wait for less than a millisecond: it rounds every time up to whole milliseconds of the system's timer, so "20 microseconds" are 1 to 2 ms there, and up to 15.6 if the
 * system does not give the process a finer timer. A thread that is woken goes on at once, on every system. So whoever ends what somebody waits for says so, and the time of a wait is only for what
 * nobody announces.
 */
public final class Nap {

    /** Only for tests: no wait is shorter than this, as on Windows, unless the thread is woken. */
    private static final long LEAST = Long.getLong("weft.nap.leastMicros", 0L) * 1_000L;
    private static final Switch SWITCH = Switch.of("waits", true);
    private static final boolean COARSE = SWITCH.enabled() && (System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("windows") || Boolean.getBoolean("weft.nap.coarse"));
    /** Should there be a place that forgets to wake, it costs this much and does not hold up the server. */
    private static final long NET = 50_000_000L;

    private Nap() {
    }

    /** Whether a short wait takes a millisecond or more here. */
    public static boolean isCoarse() {
        return COARSE;
    }

    /**
     * For the locks of the chunk system, by a thread that finds one taken and cannot enter itself among those that wait for it, because its owner has just let go or takes back what it has got of a larger
     * area. That is over in less than a microsecond, unless the owner has lost its processor. The library parks here for a microsecond at a time.
     *
     * @return the number of failures for the next time
     */
    public static long contended(final long failures) {
        if (failures < 128L) {
            for (long i = 0; i < failures; ++i) {
                Thread.onSpinWait();
            }
            return failures << 1;
        }
        if (!SWITCH.on()) {
            if (failures >= 1_200L) {
                Thread.yield();
            }
            LockSupport.parkNanos(failures < 1_200L ? 1_000L : 100_000L * failures);
        } else if (failures < 1_200L) {
            for (int i = 0; i < 32; ++i) {
                Thread.onSpinWait();
            }
            Thread.yield();
        } else {
            LockSupport.parkNanos(1_000_000L);
        }
        return failures + 1L;
    }

    /** For what nobody announces: looks again after this time. */
    public static void nanos(final Object blocker, final long nanos) {
        LockSupport.parkNanos(blocker, Math.max(nanos, LEAST));
    }

    /** Who waits for a chunk in the middle of a tick, or null. */
    private static volatile Thread forChunk;

    /** Server thread, while it waits for a chunk: until {@link #chunkWork} says that the chunk system has something for it, or for this long. */
    public static void forChunk(final Object blocker, final BooleanSupplier isReady, final long nanos) {
        forChunk = Thread.currentThread();
        if (!isReady.getAsBoolean()) {
            nanos(blocker, nanos);
        }
        forChunk = null;
    }

    /** Any thread: the chunk system has a task for the server thread, or a chunk that somebody waits for is there. */
    public static void chunkWork() {
        final Thread thread = forChunk;
        if (thread != null) {
            LockSupport.unpark(thread);
        }
    }

    /**
     * Until somebody wakes this thread. It has to write that it sleeps before it looks for the last time whether it has to, and who wakes it writes what it waits for before he looks whether it sleeps,
     * both in volatile fields. It can also return without a reason.
     */
    public static void untilWoken(final Object blocker) {
        LockSupport.parkNanos(blocker, NET);
    }
}
