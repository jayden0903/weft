package weft.area;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import weft.lane.Lane;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** The main thread and an area thread wait for each other for so long that both give up their cores. Nobody may rely on looking again after a while: on Windows that is 1 to 16 ms, and here 50. */
class LongTurnTest {

    private static final int ROUNDS = 60;
    /** More than the time that anybody spins. */
    private static final long LONG = 1_500_000L;
    /** If a wake is forgotten each round takes more than 45 ms. */
    private static final long MOST = 12_000_000L * ROUNDS;

    private static void busy(final long nanos) {
        for (final long until = System.nanoTime() + nanos; System.nanoTime() - until < 0L; ) {
            Thread.onSpinWait();
        }
    }

    /** @param each what the main thread does while the other one has one turn after the other */
    private static void run(final long turn, final java.util.function.Consumer<Area> each) throws InterruptedException {
        assumeTrue(Areas.ENABLED, "needs -Dweft.areas=true");
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread main = new TickThread(() -> {
            Crew.start(1);
            Areas.begin(true);
            final Area area = new Area(null, 0, false);
            final AtomicBoolean ends = new AtomicBoolean();
            final AtomicBoolean over = new AtomicBoolean();
            Crew.publish(new Work() {
                @Override
                protected void work() {
                    final Here here = Here.now();
                    if (Crew.slot() != 1) {
                        return; // a spare thread
                    }
                    here.enter(area);
                    try {
                        while (!ends.get()) {
                            Lane.between(here);
                            busy(turn);
                        }
                    } finally {
                        here.leave();
                        over.set(true);
                        Lane.wakeMain();
                    }
                }
            }, 1);
            try {
                each.accept(area);
            } finally {
                ends.set(true);
                Lane.serveUntil(over::get);
                Crew.withdraw();
                Areas.end();
                Crew.stop();
            }
        }, "test main");
        main.setUncaughtExceptionHandler((thread, thrown) -> failure.set(thrown));
        main.start();
        main.join(120_000L);
        assertFalse(main.isAlive(), "it hangs");
        assertNull(failure.get(), () -> failure.get().toString());
    }

    @Test
    void whoEndsALongTurnWakesTheMainThread() throws InterruptedException {
        run(LONG, area -> {
            long waited = 0L;
            for (int i = 0; i < ROUNDS; ++i) {
                final long start = System.nanoTime();
                Lane.reach(area);
                waited += System.nanoTime() - start;
                assertTrue(area.isAtRest());
                Lane.over();
                busy(LONG / 3L);
            }
            assertTrue(waited < MOST, "waited " + waited / 1_000_000L + " ms");
        });
    }

    @Test
    void whoGivesAnAreaBackWakesItsThread() throws InterruptedException {
        run(10_000L, area -> {
            long waited = 0L;
            for (int i = 0; i < ROUNDS; ++i) {
                Lane.reach(area);
                busy(LONG); // the thread of the area sleeps by now
                Lane.over();
                final long start = System.nanoTime();
                while (area.state() != Area.State.RUN) {
                    Thread.onSpinWait();
                }
                waited += System.nanoTime() - start;
            }
            assertTrue(waited < MOST, "waited " + waited / 1_000_000L + " ms");
        });
    }

    @Test
    void whoDoesNotGetAnAreaInTimeLeavesItAlone() throws InterruptedException {
        run(20_000_000L, area -> {
            int without = 0;
            for (int i = 0; i < 10; ++i) {
                final long start = System.nanoTime();
                if (Lane.reachWithin(List.of(area), 1_000_000L)) {
                    assertTrue(area.isAtRest() && area.isWanted());
                    Lane.over();
                } else {
                    ++without;
                    assertFalse(area.isWanted());
                    assertTrue(System.nanoTime() - start < 15_000_000L);
                }
                busy(3_000_000L);
            }
            assertTrue(without > 0);
        });
    }
}
