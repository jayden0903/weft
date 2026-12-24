package weft.area;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.opentest4j.TestAbortedException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** What the main thread hands out before the areas and takes back afterwards, and threads that stay awake for a while. */
class SlateTest {

    private static Slate slate(final int areas) {
        final Slate slate = new Slate();
        slate.count = areas;
        slate.asked = new int[areas * Budgets.KINDS + 3];
        slate.left = new int[areas * Budgets.KINDS + 3];
        return slate;
    }

    @Test
    void budgetsAreHandedOutToTheLast() {
        final SplittableRandom random = new SplittableRandom(4);
        for (int round = 0; round < 20_000; ++round) {
            final int areas = 1 + random.nextInt(40);
            final int kind = random.nextInt(Budgets.KINDS);
            final int all = random.nextInt(4) == 0 ? 0 : random.nextInt(200);
            final int tick = random.nextInt(1 << 30);
            final Slate slate = slate(areas);
            final int[] asked = new int[areas];
            for (int i = 0; i < areas; ++i) {
                slate.asked[i * Budgets.KINDS + kind] = asked[i] = random.nextInt(3) == 0 ? random.nextInt(300) : 0;
            }
            Budgets.give(slate, kind, all, tick);
            // the rule as it was before there were tables: around once, beginning with another area each tick
            long weights = 0L;
            for (final int one : asked) {
                weights += 1L + 64L * Math.min(one, all);
            }
            long before = 0L;
            int given = 0;
            for (int i = 0; i < areas; ++i) {
                final int area = (tick % areas + i) % areas;
                before += 1L + 64L * Math.min(asked[area], all);
                final int share = (int)(all * before / weights) - given;
                given += share;
                assertEquals(share, slate.left[area * Budgets.KINDS + kind]);
            }
            assertEquals(all, given);
        }
    }

    @Test
    void threadsStayAwakeAndGoToSleep() throws InterruptedException {
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread main = new TickThread(() -> {
            Crew.start(3);
            final AtomicInteger done = new AtomicInteger();
            for (int round = 1; round <= 2_000; ++round) {
                if (round % 3 != 0) {
                    Crew.expectWork(round % 7 == 0 ? 1L : 200_000L);
                }
                if (round % 5 == 0) {
                    Crew.release();
                }
                if (round % 400 == 0) {
                    try {
                        Thread.sleep(2L);
                    } catch (final InterruptedException exception) {
                        throw new AssertionError(exception);
                    }
                }
                final AtomicInteger left = new AtomicInteger(3);
                Crew.publish(new Work() {
                    @Override
                    protected void work() {
                        done.incrementAndGet();
                        left.decrementAndGet();
                    }
                }, 3);
                final long start = System.nanoTime();
                while (left.get() != 0) { // every thread comes, however long it has slept
                    assertTrue(System.nanoTime() - start < 10_000_000_000L, "a thread was not woken");
                    Thread.onSpinWait();
                }
                Crew.withdraw();
            }
            assertEquals(6_000, done.get());
            Crew.stop();
        }, "test main");
        main.setUncaughtExceptionHandler((thread, thrown) -> failure.set(thrown));
        main.start();
        main.join(60_000L);
        assertTrue(!main.isAlive(), "it hangs");
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    @Test
    void whoDoesNotTakePartSleeps() throws InterruptedException {
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread main = new TickThread(() -> {
            Crew.start(3);
            try {
                assumeTrue(Crew.haveOwnCores());
                final ThreadMXBean beans = ManagementFactory.getThreadMXBean();
                Crew.hold();
                Thread.sleep(20L); // all three are awake
                Crew.use(1);
                Thread.sleep(20L);
                long before = Crew.cpuNanos(beans);
                long start = System.nanoTime();
                for (int i = 0; i < 150; ++i) { // or they sleep after a while, see below
                    Crew.hold();
                    Thread.sleep(2L);
                }
                final double busy = (double)(Crew.cpuNanos(beans) - before) / (System.nanoTime() - start);
                assertTrue(busy < 1.2, () -> busy + " threads are awake, one takes part");
                Crew.use(3);
                Crew.hold(); // and now the main thread waits for a chunk
                Thread.sleep(20L);
                before = Crew.cpuNanos(beans);
                start = System.nanoTime();
                Thread.sleep(300L);
                final double left = (double)(Crew.cpuNanos(beans) - before) / (System.nanoTime() - start);
                assertTrue(left < 0.3, () -> left + " threads are still awake");
            } catch (final InterruptedException exception) {
                throw new AssertionError(exception);
            } finally {
                Crew.release();
                Crew.stop();
            }
        }, "test main");
        main.setUncaughtExceptionHandler((thread, thrown) -> failure.set(thrown));
        main.start();
        main.join(60_000L);
        assertTrue(!main.isAlive(), "it hangs");
        if (failure.get() != null && !(failure.get() instanceof TestAbortedException)) {
            throw new AssertionError(failure.get());
        }
    }
}
