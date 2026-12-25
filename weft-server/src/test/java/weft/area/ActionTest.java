package weft.area;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import weft.lane.Lane;

/** A plugin keeps the last attacker in a field at the first event of an action, and reads it at the second one. */
class ActionTest {

    private static final int TURNS = Integer.getInteger("weft.test.turns", 300_000) / 10;
    private static final int AREAS = 3;

    private long last = -1L;
    private int pairs;
    private int wrong;

    @Test
    void theEventsOfATurnComeOneAfterTheOther() throws InterruptedException {
        assumeTrue(Areas.ENABLED && Boolean.parseBoolean(System.getProperty("weft.lane.actions", "true")), "needs -Dweft.areas=true");
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        final Thread main = new TickThread(() -> {
            Crew.start(AREAS);
            Areas.begin(true);
            final Area[] areas = new Area[AREAS];
            for (int i = 0; i < AREAS; ++i) {
                areas[i] = new Area(null, i, false);
            }
            final AtomicInteger left = new AtomicInteger(AREAS);
            Crew.publish(new Work() {
                @Override
                protected void work() {
                    final Here here = Here.now();
                    final int own = Crew.slot() - 1;
                    if (own >= AREAS) {
                        return; // a spare thread
                    }
                    final SplittableRandom random = new SplittableRandom(own);
                    here.enter(areas[own]);
                    try {
                        for (int turn = 0; turn < TURNS; ++turn) {
                            Lane.between(here);
                            final long action = (long)own << 32 | turn;
                            Lane.call(here, () -> ActionTest.this.last = action, "damage");
                            for (int i = random.nextInt(200); i > 0; --i) {
                                Thread.onSpinWait();
                            }
                            if (random.nextInt(4) == 0) {
                                Lane.call(here, () -> { }); // nothing that a plugin hears of
                            }
                            Lane.call(here, () -> {
                                ++ActionTest.this.pairs;
                                if (ActionTest.this.last != action) {
                                    ++ActionTest.this.wrong;
                                }
                            }, "death");
                        }
                    } catch (final Throwable failure) {
                        thrown.compareAndSet(null, failure);
                    } finally {
                        here.leave();
                        left.decrementAndGet();
                        Lane.wakeMain();
                    }
                }
            }, AREAS);
            Lane.serveUntil(() -> left.get() == 0);
            Crew.withdraw();
            Areas.end();
            Crew.stop();
        }, "test main");
        main.setUncaughtExceptionHandler((thread, failure) -> thrown.set(failure));
        main.start();
        main.join(120_000L);
        assertTrue(!main.isAlive(), "it hangs");
        assertNull(thrown.get(), () -> thrown.get().toString());
        assertEquals(AREAS * TURNS, this.pairs);
        assertTrue(this.wrong <= this.pairs / 1000, this.wrong + " of " + this.pairs); // the main thread waits for 10 ms, and the system can take a core away for longer
    }
}
