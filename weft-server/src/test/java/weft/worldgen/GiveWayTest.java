package weft.worldgen;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.MoonriseCommon;
import ca.spottedleaf.moonrise.common.util.TickThread;
import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;

/** Who rests while a tick runs. */
class GiveWayTest {

    private static long restMillis(final boolean serverThread) throws Exception {
        final long[] time = new long[1];
        final Runnable run = () -> {
            final long start = System.nanoTime();
            GiveWay.rest();
            time[0] = System.nanoTime() - start;
        };
        final Thread thread = serverThread ? new TickThread(run, "Server thread") : new Thread(run, "worker");
        thread.start();
        thread.join();
        return time[0] / 1_000_000L;
    }

    /** It did: 50 ms for each chunk whose steps it had to go through itself, on machines with two processors per core. */
    @Test
    void theServerThreadNeverRests() throws Exception {
        final Field more = GiveWay.class.getDeclaredField("more");
        more.setAccessible(true);
        final int before = MoonriseCommon.WORKER_POOL.getCoreThreads().length;
        MoonriseCommon.WORKER_POOL.adjustThreadCount(4);
        GiveWay.tick(true);
        try {
            more.set(null, 100); // so that somebody rests on every machine
            restMillis(false); // loads classes
            assertTrue(restMillis(false) >= 20L);
            assertTrue(restMillis(true) < 20L);
        } finally {
            more.set(null, 0);
            GiveWay.tick(false);
            MoonriseCommon.WORKER_POOL.adjustThreadCount(before);
        }
    }

    /** A clock that moves in steps of 15.6 ms made one tick in two of a healthy server look as if it had not got its processor, and the land came later for it. */
    @Test
    void aCoarseClockIsNoShortage() {
        final long step = 15_625_000L;
        for (long wall = 25_000_000L; wall < 200_000_000L; wall += 500_000L) {
            for (long start = 0L; start < step; start += 625_000L) {
                final long own = (start + wall) / step * step - start / step * step; // it ran all the time
                assertFalse(GiveWay.isShort(wall, own, 16_000_000L), wall + " ns from " + start);
            }
            assertTrue(GiveWay.isShort(wall, wall / 2L, 0L));
            assertFalse(GiveWay.isShort(wall, wall * 4L / 5L, 0L));
        }
        assertTrue(GiveWay.isShort(80_000_000L, 31_250_000L, 16_000_000L)); // and a real one is still seen
        assertFalse(GiveWay.isShort(20_000_000L, 0L, 0L));
    }

    /** The number of the system: the pauses of the garbage collector and the waits for the disk are not in it. */
    @Test
    void whatTheSystemCounts() {
        assertTrue(GiveWay.isShort(80_000_000L, 11_000_000L));
        assertFalse(GiveWay.isShort(80_000_000L, 9_000_000L));
        assertFalse(GiveWay.isShort(20_000_000L, 19_000_000L));
    }
}
