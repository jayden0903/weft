package weft.net;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which network thread gets a new connection, and when another one is opened. */
class LoopLoadTest {

    @Test
    void fourThreadsForFewPlayers() {
        assertEquals(4, LoopLoad.open(0, 0.0, 50, 9));
        assertEquals(4, LoopLoad.open(199, 1.9, 50, 9));
        assertEquals(4, LoopLoad.open(30, 0.4, 25, 4));
    }

    @Test
    void moreForManyPlayers() {
        assertEquals(5, LoopLoad.open(200, 1.0, 50, 9));
        assertEquals(9, LoopLoad.open(200, 1.0, 25, 9));
        assertEquals(9, LoopLoad.open(2000, 1.0, 50, 9)); // not more than half of the processors
        assertEquals(4, LoopLoad.open(2000, 1.0, 50, 4));
    }

    @Test
    void moreIfThoseThatAreOpenAreBusy() {
        assertEquals(8, LoopLoad.open(100, 3.7, 50, 9));
        assertEquals(6, LoopLoad.open(100, 3.7, 50, 6)); // but not more than there are
    }

    @Test
    void theFewestConnectionsIfNobodyIsBusy() {
        assertEquals(2, LoopLoad.choose(new double[] {0.01, 0.0, 0.02, 0.0, 0.0}, new int[] {3, 3, 2, 3, 0}, new int[5], 4, 0));
    }

    @Test
    void theLeastBusyOneOtherwise() {
        assertEquals(1, LoopLoad.choose(new double[] {0.9, 0.3, 0.8, 0.7}, new int[] {10, 50, 10, 10}, new int[4], 4, 3));
    }

    @Test
    void aThreadThatIsAwakeAnywayMayBeUsed() {
        assertEquals(5, LoopLoad.choose(new double[] {0.4, 0.4, 0.4, 0.4, 0.0, 0.1}, new int[] {10, 10, 10, 10, 0, 2}, new int[6], 4, 0));
    }

    /** Everybody joins again after a restart: no look in between, and all of them have to be spread. */
    @Test
    void manyAtOnce() {
        final double[] busy = new double[8];
        final int[] connections = new int[8];
        final int[] given = new int[8];
        for (int i = 0; i < 200; ++i) {
            final int chosen = LoopLoad.choose(busy, connections, given, LoopLoad.open(i, 0.0, 25, 8), i);
            ++connections[chosen];
            ++given[chosen];
        }
        for (final int count : connections) {
            assertTrue(count >= 24 && count <= 26, java.util.Arrays.toString(connections));
        }
    }

    /** One thread has the fighters: those who come do not go there, and not all of them to the same one. */
    @Test
    void manyAtOnceWithOneBusyThread() {
        final double[] busy = {0.8, 0.1, 0.1, 0.1};
        final int[] connections = {20, 20, 20, 20};
        final int[] given = new int[4];
        for (int i = 0; i < 60; ++i) {
            final int chosen = LoopLoad.choose(busy, connections, given, 4, i);
            ++connections[chosen];
            ++given[chosen];
        }
        assertEquals(20, connections[0]);
        assertTrue(Math.abs(connections[1] - connections[2]) <= 1 && Math.abs(connections[2] - connections[3]) <= 1);
    }

    /** A thread that has just been opened has few connections and much to do for them, because they are joining. It still gets the next ones. */
    @Test
    void thoseWhoJoinDoNotFillTheOldThreads() {
        final int chosen = LoopLoad.choose(new double[] {0.35, 0.35, 0.35, 0.35, 0.3}, new int[] {50, 50, 50, 50, 5}, new int[5], 5, 0);
        assertEquals(4, chosen);
    }
}
