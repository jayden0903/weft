package weft.area;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class AllotTest {

    private static final double MS = 1.0E6;

    private static Loud load(final double own, final double plugins, final double calls, final double packets) {
        final Loud load = new Loud();
        load.add(own * MS, plugins * MS, calls, packets);
        return load;
    }

    private static void check(final int threads, final Loud[] loads, final boolean... expected) {
        assertArrayEquals(expected, Allot.ofServerThread(loads, threads, weft.lane.HandOver.LEAST));
    }

    @Test
    void theOnlyAreaIsTheServerThreadsOwnIfAnybodyListens() {
        check(6, new Loud[] {load(10, 10, 1500, 0)}, true);
        check(6, new Loud[] {load(10, 0.01, 2, 0)}, true);
        check(6, new Loud[] {load(10, 0, 0, 500)}, true);
    }

    @Test
    void areasWithoutPluginsAreForWhoeverHasTime() {
        check(6, new Loud[] {load(10, 0, 0, 0), load(3, 0, 0, 0)}, false, false);
    }

    @Test
    void theLoudOneOfSeveral() {
        check(6, new Loud[] {load(5, 0, 0, 0), load(4, 6, 1000, 0), load(3, 0, 0, 0)}, false, true, false);
    }

    @Test
    void theServerThreadTakesNoneIfTheCallsOfTheOthersWouldWaitForIt() {
        // it has 3 ms for each of them; with the 8 ms of one of them the tick would last 13 ms instead of 11
        check(6, new Loud[] {load(8, 2, 400, 0), load(8, 2, 400, 0)}, false, false);
    }

    @Test
    void oneOfTwoWhereNearlyEverythingIsPlugins() {
        check(6, new Loud[] {load(3, 8, 1600, 0), load(3, 1, 200, 0)}, true, false);
        check(6, new Loud[] {load(3, 8, 1600, 0), load(9, 1, 20, 0)}, true, false);
    }

    @Test
    void aFewCallsDoNotBindTheServerThread() {
        // four areas alike: it takes one like everybody else, and answers the others between two turns
        check(4, new Loud[] {load(4, 0.1, 10, 0), load(4, 0.1, 10, 0), load(4, 0.1, 10, 0), load(4, 0.1, 10, 0)}, false, false, false, false);
    }
}
