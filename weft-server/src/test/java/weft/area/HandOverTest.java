package weft.area;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import weft.lane.HandOver;
import weft.lane.Lane;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** An area thread that stands more than it works gives what is left to the server thread. */
class HandOverTest {

    private static final int TURNS = 400;

    /** One list of turns, each with a call. */
    private static final class Turns {
        final List<Integer> order = new ArrayList<>();
        int onServerThread;
        long calls;
        boolean handedOver;
        String times = "";

        void run(final Here here, final int from) {
            for (int i = from; i < TURNS; ++i) {
                if (HandOver.isDue(here)) {
                    final int next = i;
                    this.handedOver = true;
                    HandOver.rest(here, () -> this.run(Here.now(), next));
                    return;
                }
                Lane.between(here);
                final int turn = i;
                if (!here.ofAreaThread) {
                    ++this.onServerThread;
                }
                if (here.ofAreaThread) {
                    for (final long start = System.nanoTime(); System.nanoTime() - start < 10_000L; ) { // if the next call comes within 3 microseconds the server thread waits for it, and then no call takes long
                        Thread.onSpinWait();
                    }
                    Lane.call(here, () -> this.order.add(turn));
                } else if (Lane.open()) { // as the event manager does it on the server thread
                    try {
                        this.order.add(turn);
                    } finally {
                        Lane.close();
                    }
                } else {
                    this.order.add(-1);
                }
            }
        }
    }

    /** @param slow how long the server thread takes to notice a call, in nanoseconds: as if it had no processor */
    private static Turns run(final long slow) throws InterruptedException {
        assumeTrue(Areas.ENABLED, "needs -Dweft.areas=true");
        final Turns turns = new Turns();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread main = new TickThread(() -> {
            Crew.start(1);
            Areas.begin(true);
            final Area area = new Area(null, 0, false);
            final AtomicBoolean done = new AtomicBoolean();
            Crew.publish(new Work() {
                @Override
                protected void work() {
                    final Here here = Here.now();
                    if (Crew.slot() != 1) {
                        return; // a spare one
                    }
                    here.enter(area);
                    HandOver.begin(here);
                    final long before = here.calls;
                    try {
                        turns.run(here, 0);
                    } catch (final Throwable thrown) {
                        failure.compareAndSet(null, thrown);
                    } finally {
                        turns.calls = here.calls - before;
                        turns.times = String.format("%d us in calls, %d of them for the listeners, %d in all", (here.waited - here.waitedBefore) / 1000, (here.served - here.servedBefore) / 1000, (System.nanoTime() - here.since) / 1000);
                        here.leave();
                        done.set(true);
                    }
                }
            }, 1);
            while (!done.get()) {
                if (Lane.isCalled() && slow != 0L) {
                    LockSupport.parkNanos(slow);
                }
                Lane.serve();
            }
            Crew.withdraw();
            HandOver.endAreas();
            Areas.end();
            Crew.stop();
        }, "test main");
        main.setUncaughtExceptionHandler((thread, thrown) -> failure.set(thrown));
        main.start();
        main.join(60_000L);
        assertTrue(!main.isAlive(), "it hangs");
        assertNull(failure.get(), () -> failure.get().toString());
        return turns;
    }

    private static void everybodyOnce(final Turns turns) {
        assertEquals(TURNS, turns.order.size());
        for (int i = 0; i < TURNS; ++i) {
            assertEquals(i, turns.order.get(i));
        }
        assertTrue(turns.calls >= TURNS, () -> "it knows how many calls there would have been: " + turns.calls);
    }

    @Test
    void whatIsLeftGoesToTheServerThread() throws InterruptedException {
        HandOver.endAreas(); // what other tests have called does not count
        final Turns turns = run(300_000L);
        everybodyOnce(turns);
        assertTrue(turns.handedOver, () -> turns.times);
        assertTrue(turns.onServerThread > 0, () -> turns.onServerThread + " turns there");
        assertTrue(HandOver.price() > HandOver.LEAST, () -> "what a call cost was measured: " + HandOver.price());
    }

    @Test
    void withoutCallsNobodyHandsOver() throws InterruptedException {
        final Turns turns = run(0L);
        everybodyOnce(turns);
    }
}
